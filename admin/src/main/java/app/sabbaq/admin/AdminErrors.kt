package app.sabbaq.admin

import app.sabbaq.LocaleManager

/**
 * The words for the refusals the administration functions raise (`raise exception '<code>'` in an `admin_*` function),
 * so a refused action says why instead of a generic «could not» (review admin #6). `AdminErrorsTest` fails when a
 * migration raises a code from an `admin_*` function that has no words here.
 */
object AdminErrors {
    private val CODE = Regex("^[a-z][a-z0-9_]{1,48}$")

    /** Arabic and English for each code. */
    internal val WORDS: Map<String, Pair<String, String>> = mapOf(
        // 0114: «suspend the account» never bans an administrator (403, not a session failure: FeatureException.NOT_SESSION).
        "admin_account" to ("لا يُوقَف حساب مدير. أزله من «المدراء» أولًا." to "An administrator's account cannot be suspended. Remove them from administrators first."),
        "role_scope" to ("هذا الملف خارج صلاحيات دورك: الدعم يحذف ملفات المحادثات، والمدفوعات صور الإيصالات." to "This file is outside your role: support deletes conversation files, payments the receipt photos."),
        "not_your_note" to ("تحذف ملاحظاتك أنت فقط؛ ملاحظة مدير آخر يحذفها هو أو مدير بصلاحيات كاملة." to "You delete only your own notes; another administrator's note is theirs or a full administrator's to delete."),
        "limited_days" to ("صلاحيتك تمنح حتى 744 يومًا في المرة (أطول خطة اشتراك)؛ الأكثر لمدير كامل الصلاحيات." to "Your role grants up to 744 days at a time (the longest plan); more needs a full administrator."),
        "bad_phone" to ("الرقم غير صالح: اكتبه 05… أو 07… أو بالمفتاح الدولي." to "Not a valid number: write it 05…, 07… or with the country code."),
        "same_phone" to ("هذا هو رقمه الحالي." to "That is already their number."),
        "taken" to ("الرقم على حساب آخر؛ احذف ذلك الحساب أو غيّر رقمه أولًا." to "The number is on another account; delete that account or change its number first."),
        "blocked_phone" to ("الرقم في قائمة الحظر." to "The number is on the block list."),
        "still_blocked_by_other" to ("رُفع حظره، لكنه ما زال مرفوضًا: جواله أو رقمه أو بصمته مشتركة مع حساب محظور آخر. ارفع حظر ذلك الحساب." to "The block was lifted, but the account is still refused: its phone, number or fingerprint is shared with another blocked account. Lift that account's block."),
        "full_admin_only" to ("هذا الإجراء لمدير كامل الصلاحيات فقط." to "Only a full administrator does this."),
        // 0210: an administrator never acts on an agency or an agent's driver that is their own account.
        "own_account" to ("لا تتصرف في وكالة أو سائق هو حسابك أو من سائقي وكالتك؛ يفعله مدير آخر." to "You do not act on an agency or a driver that is your own account or your agency's; another administrator does."),
        // «المدراء» (Gemini 279 #184: these were written in the card itself).
        "no_account" to ("لا يوجد حساب بهذا البريد أو الجوال. يجب أن يسجّل الدخول في سبّاق مرة أولًا." to "No account with this e-mail or phone. They must sign in to Sabbaq once first."),
        "already_admin" to ("هذا الحساب مدير بالفعل." to "This account is already an administrator."),
        "blocked_account" to ("هذا الحساب محظور أو مرفوض؛ لا يصير مديرًا." to "This account is blocked or refused; it cannot become an administrator."),
        "ambiguous" to ("أكثر من حساب بهذا البريد؛ استخدم الجوال." to "More than one account has this e-mail; use the phone."),
        "bad_identity" to ("اكتب الجوال كاملًا: 05XXXXXXXX أو +966… أو +962…" to "Write the full phone: 05XXXXXXXX, +966… or +962…"),
        "self" to ("لا يمكنك إزالة نفسك." to "You cannot remove yourself."),
        "last_admin" to ("لا يمكن إزالة آخر مدير." to "The last administrator cannot be removed."),
        // «الإعلانات» (they were written in AdminAnnouncements).
        "bad_title" to ("اكتب عنوانًا من 1 إلى ${app.sabbaq.notifications.Announcements.MAX_TITLE} حرفًا." to "Write a title of 1 to ${app.sabbaq.notifications.Announcements.MAX_TITLE} characters."),
        "bad_body" to ("النص أطول من ${app.sabbaq.notifications.Announcements.MAX_BODY} حرف." to "The text is longer than ${app.sabbaq.notifications.Announcements.MAX_BODY} characters."),
        "bad_button_label" to ("لكل زر كلمات من 1 إلى ${app.sabbaq.notifications.Announcements.MAX_LABEL} حرفًا." to "Each button needs 1 to ${app.sabbaq.notifications.Announcements.MAX_LABEL} characters."),
        "bad_button_url" to ("رابط الزر يجب أن يبدأ بـ https:// أو يكون صفحة من صفحات سبّاق." to "A button link must start with https:// or be one of Sabbaq's pages."),
        "bad_buttons" to ("ثلاثة أزرار على الأكثر." to "Three buttons at most."),
        "bad_icon" to ("الأيقونة غير معروفة." to "The icon is not known."),
        // 0165: a switch turned on before what it needs is there.
        "needs_google_key" to ("ضع مفتاح Google أولًا في «الإعدادات ← المناطق والمواقع ← تحديد المواقع»." to "Set the Google key first in Settings → Places → Geocoding."),
        "needs_google_geocode" to ("شغّل «تحديد العناوين بـGoogle» أولًا." to "Turn on «Google address lookup» first."),
        "needs_bank_details" to ("أكمل بيانات التحويل لهذه الدولة أولًا (الآيبان أو CliQ واسم المستفيد) في «المدفوعات ← التحويل البنكي»." to "Complete this country’s transfer details first (IBAN or CliQ and the beneficiary) in Payments → Bank transfer."),
        "needs_message" to ("اكتب رسالة الصيانة باللغتين أولًا في بطاقة «وضع الصيانة»." to "Write the maintenance message in both languages first in the «Maintenance notice» card."),
        "unknown_switch" to ("مفتاح غير معروف لهذا الخادم؛ حدّث تطبيق الإدارة." to "A switch this server does not know; update the administration app."),
        "reserved_note" to ("الملاحظة لا تبدأ بكلمة «autoheal»: هذه البادئة للإصلاح الذاتي وحده." to "A note never starts with «autoheal»: that prefix is the self-repair's own."),
        "self_grant" to ("لا يمدّد مدير محدود الصلاحيات اشتراك حسابه بنفسه." to "A limited administrator does not extend their own account."),
        "driver_blocked" to ("الحساب محظور أو مرفوض؛ ارفع الحظر أو أعد تفعيله قبل إضافة أيام." to "The account is blocked or refused; lift the block or reactivate it before adding days."),
        "invalid_page" to ("صفحة غير صالحة في القائمة؛ أعد تحميلها." to "Not a valid page of the list; reload it."),
        "bad_action" to ("نوع العمل غير مقبول." to "That action is not accepted."),
        "bad_actor" to ("المنفّذ المختار غير معروف." to "The chosen actor is not known."),
        "bad_batch" to ("اسم الدفعة غير مقبول." to "The batch name is not accepted."),
        "bad_code" to ("الكود غير صالح." to "The code is not valid."),
        "bad_commercial_policy" to ("إعدادات العرض غير مقبولة؛ راجع الحقول." to "The offer settings are not accepted; check the fields."),
        "bad_count" to ("العدد خارج الحدود المسموحة." to "The count is outside the allowed range."),
        "bad_days" to ("عدد الأيام خارج الحدود المسموحة." to "The number of days is outside the allowed range."),
        "bad_filter" to ("التصفية غير معروفة." to "The filter is not known."),
        "bad_hours" to ("عدد الساعات خارج الحدود المسموحة." to "The number of hours is outside the allowed range."),
        "bad_kind" to ("النوع غير مقبول." to "The kind is not accepted."),
        "bad_months" to ("عدد الأشهر خارج الحدود المسموحة." to "The number of months is outside the allowed range."),
        "bad_note" to ("الملاحظة طويلة أو غير مقبولة." to "The note is too long or not accepted."),
        "bad_page" to ("الصفحة المطلوبة غير صالحة." to "The requested page is not valid."),
        "bad_profile" to ("ملف التطبيق غير صالح." to "The app profile is not valid."),
        "bad_purchase_contact_url" to ("رابط التواصل للشراء غير صالح." to "The purchase contact link is not valid."),
        "bad_reason" to ("السبب مطلوب أو طويل جدًا." to "A reason is required, or it is too long."),
        "bad_review" to ("قرار المراجعة غير مقبول." to "The review decision is not accepted."),
        "bad_search" to ("نص البحث غير مقبول." to "The search text is not accepted."),
        "bad_segment" to ("المجموعة المختارة غير معروفة." to "The chosen group is not known."),
        "bad_settings" to ("الإعدادات غير مقبولة؛ راجع الحقول." to "The settings are not accepted; check the fields."),
        "bad_status" to ("الحالة المطلوبة غير مقبولة." to "The requested status is not accepted."),
        "bad_value" to ("القيمة غير مقبولة." to "The value is not accepted."),
        "bad_view_id" to ("معرّف الإعلان غير صالح." to "The announcement id is not valid."),
        "bad_whatsapp_number" to ("رقم واتساب غير صالح." to "The WhatsApp number is not valid."),
        "code_not_revocable" to ("لا يمكن إلغاء هذا الكود: استُخدم أو أُلغي من قبل." to "This code cannot be revoked: it was used or revoked already."),
        "code_taken" to ("رمز الدعوة مستخدم لحساب آخر." to "That invite code belongs to another account."),
        "commercial_policy_missing" to ("إعدادات العرض غير موجودة على الخادم." to "The offer settings are missing on the server."),
        "commercial_policy_required" to ("يلزم حفظ إعدادات العرض أولًا." to "The offer settings must be saved first."),
        "driver_not_found" to ("لم يعد هذا السائق موجودًا." to "This driver no longer exists."),
        "expiry_in_past" to ("تاريخ الانتهاء في الماضي." to "The end date is in the past."),
        "invalid_cap" to ("الحد غير صالح." to "The cap is not valid."),
        "invalid_code" to ("الرمز غير صالح." to "The code is not valid."),
        "invalid_guide" to ("النص ناقص أو طويل: العنوان حتى 80 حرفًا والشرح حتى 400 باللغتين." to "Missing or too long: the title up to 80 characters and the how-to up to 400, in both languages."),
        // The administration's road alert (0219).
        "invalid_category" to ("النوع شرطة أو حاجز مروري فقط." to "The kind is police or a traffic checkpoint only."),
        "invalid_city" to ("المدينة غير صالحة." to "Not a valid city."),
        "invalid_hours" to ("المدة من ساعة إلى 24 ساعة." to "The lifetime is 1 to 24 hours."),
        "invalid_point" to ("الموقع غير صالح: انسخ الإحداثيات من خرائط جوجل." to "Not a valid place: copy the coordinates from Google Maps."),
        "invalid_settings" to ("الإعدادات غير صالحة: المدة من 5 دقائق إلى 24 ساعة." to "Not valid settings: the lifetime is 5 minutes to 24 hours."),
        "account_blocked" to ("الحساب محظور؛ ارفع الحظر أولًا." to "The account is blocked; lift the block first."),
        "invalid_correlation_id" to ("معرّف الطلب غير صالح." to "The request id is not valid."),
        "invalid_decision" to ("القرار غير مقبول." to "The decision is not accepted."),
        "invalid_driver" to ("السائق غير صالح." to "The driver is not valid."),
        "invalid_id" to ("المعرّف غير صالح." to "The id is not valid."),
        "invalid_kind" to ("النوع غير مقبول." to "The kind is not accepted."),
        "invalid_lexicon" to ("المعجم غير صالح؛ راجع الكلمات." to "The lexicon is not valid; check the words."),
        "invalid_limits" to ("الحدود غير صالحة." to "The limits are not valid."),
        "invalid_message" to ("نص الرسالة غير مقبول." to "The message text is not accepted."),
        "invalid_notification" to ("الإشعار غير مقبول؛ راجع العنوان والنص والرابط." to "The notification is not accepted; check the title, text and link."),
        "invalid_reaction" to ("التفاعل غير مقبول." to "The reaction is not accepted."),
        "invalid_release" to ("بيانات الإصدار غير صالحة؛ راجع الرقم والاسم والرابط والبصمة." to "The release is not valid; check the code, name, link and hash."),
        "invalid_setting" to ("الإعداد غير مقبول." to "The setting is not accepted."),
        "invalid_status" to ("الحالة غير مقبولة." to "The status is not accepted."),
        "invalid_zones" to ("قائمة المناطق غير صالحة." to "The zone list is not valid."),
        "no_driver" to ("لم يعد هذا السائق موجودًا." to "This driver no longer exists."),
        "no_phone_account" to ("لا يوجد حساب جوال بكلمة مرور لهذا السائق." to "This driver has no phone-and-password account."),
        "no_request" to ("لم يعد هذا الطلب موجودًا أو رُوجع من قبل." to "This request no longer exists or was reviewed already."),
        "not_admin" to ("هذا الحساب ليس مديرًا." to "This account is not an administrator."),
        "not_found" to ("لم يعد موجودًا؛ ربما غيّره مدير آخر. أعد التحميل." to "It no longer exists; another administrator may have changed it. Reload."),
        "bad_audience" to ("جمهور غير معروف." to "An unknown audience."),
        // 0145 (audit 20): the payments filter, the codes' end and low level, and the address cache's tools.
        "bad_country" to ("الدولة غير معروفة؛ اختر السعودية أو الأردن." to "An unknown country; choose Saudi Arabia or Jordan."),
        "bad_expiry" to ("مدة انتهاء الأكواد غير مقبولة؛ اختر واحدة من المدد المعروضة." to "That end for the codes is not accepted; choose one of the lengths offered."),
        "bad_level" to ("حد التنبيه غير مقبول؛ اكتب عددًا من 1 إلى 100000." to "That warning level is not accepted; write a number from 1 to 100000."),
        "bad_source" to ("مصدر العنوان غير معروف." to "An unknown address source."),
        "bad_key" to ("هذا العنوان غير صالح للحذف." to "This address cannot be removed as written."),
        "bad_driver" to ("معرّف السائق غير صالح." to "That driver id is not valid."),
        "bad_category" to ("تصنيف غير معروف للملاحظة." to "An unknown note category."),
        "no_note" to ("لم تعد الملاحظة موجودة؛ ربما حذفها مدير آخر." to "The note no longer exists; another administrator may have deleted it."),
        "reason_required" to ("اكتب السبب (3 أحرف على الأقل)؛ يُحفظ في سجل التدقيق." to "Write the reason (3 characters or more); the audit keeps it."),
        "not_proven" to ("لم يثبت هذا بعد بما يكفي من السائقين." to "This is not proven by enough drivers yet."),
        "too_many_ids" to ("العدد أكبر من المسموح في المرة الواحدة." to "More than allowed at once."),
        "unknown_driver" to ("السائق غير معروف." to "The driver is not known."),
        "unknown_key" to ("الإعداد غير معروف." to "The setting is not known."),
        "version_must_increase" to ("رقم الإصدار يجب أن يكون أكبر من المنشور." to "The version code must be higher than the published one."),
        // 0115 (review admin #9, #32, #36, #37, #41).
        "stale_version" to ("عدّلها مدير آخر بعد تحميلك؛ أعد التحميل ثم أعد التعديل." to "Another administrator changed it after you loaded it; reload and edit again."),
        "bad_iban" to ("الآيبان غير صحيح: رقم التحقق لا يطابق. راجع الأرقام." to "The IBAN is wrong: its check digits do not match. Check the digits."),
        "bad_client_id" to ("معرّف الإرسال غير صالح." to "The send id is not valid."),
        "bad_promo_days" to ("مدة العرض المؤقت خارج الحدود المسموحة." to "The promotion length is outside the allowed range."),
        // 0124 (roles).
        "bad_role" to ("الدور غير معروف." to "The role is not known."),
        "own_role" to ("لا يمكنك تغيير صلاحياتك بنفسك." to "You cannot change your own role."),
        "last_full_admin" to ("يجب أن يبقى مدير واحد على الأقل بصلاحيات كاملة." to "At least one administrator must keep the full role."),
        // 0123 (scheduling).
        "bad_send_at" to ("وقت الإرسال يجب أن يكون بعد دقيقة على الأقل وخلال 90 يومًا." to "The send time must be at least a minute ahead and within 90 days."),
        "bad_target" to ("المستلم غير صالح." to "The recipient is not valid."),
        // 0122 (notes on a driver).
        "invalid_note" to ("الملاحظة فارغة أو أطول من 1000 حرف." to "The note is empty or longer than 1000 characters."),
        // 0121 (ready-zone tabs).
        "unknown_zone_category" to ("في القائمة مكان نوعه ليس تبويبًا موجودًا؛ أضف التبويب أولًا أو غيّر نوع المكان." to "A place's type is not an existing tab; add the tab first or change the place's type."),
        "zone_shape" to ("مكان في القائمة حدوده خارج الدولة أو بلا مساحة أو تتقاطع مع نفسها؛ صحّحه قبل النشر." to "A place in the list lies outside the country, has no area or crosses itself; correct it before publishing."),
        "invalid_categories" to ("التبويبات غير صالحة؛ راجع المعرّف والاسمين." to "The tabs are not valid; check the id and both names."),
        "category_in_use" to ("في هذا التبويب أماكن؛ انقلها إلى نوع آخر وانشر المناطق قبل حذفه." to "This tab still holds places; move them to another type and publish the zones before removing it."),
    )

    /**
     * Refusals the server sends with 403 (errcode 42501) that are about the request, not the session: the panel says
     * them and stays open. Any other 403 is a lost administrator session and locks the panel. «full_admin_only» locked
     * the panel of a payments or support administrator who pressed a full administrator's button.
     */
    val REQUEST_REFUSALS: Set<String> = setOf("role_scope", "full_admin_only", "own_account")

    /** The words for [code] in the panel's language, or null for a code with none. */
    fun text(code: String?): String? {
        val c = code?.trim()?.takeIf { CODE.matches(it) } ?: return null
        val (ar, en) = WORDS[c] ?: return null
        return if (LocaleManager.isArabic()) ar else en
    }

    /**
     * The server's refusal code carried by a failed admin call: `FeatureException` names itself «KIND:code» when the
     * server sent a code (SupabaseClient.adminRpc), and only «KIND» otherwise.
     */
    fun codeOf(error: Throwable?): String? =
        (error as? app.sabbaq.network.SupabaseClient.FeatureException)?.serverCode?.trim()?.takeIf { CODE.matches(it) }
}
