-- 0094 (2026-11-17): Jeeny 24.1.0's in-trip chat with the passenger is a trip screen. «عرض الترجمة» (show translation)
-- was read as the accept control and the canned reply «هتأخر 10 دقائق» as minutes, so the chat read as an offer: a miss
-- for drivers with a fare condition, and a tap on «show translation» for one without. The phone's built-in trip phrases
-- now hold the chat's labels (JeenyLexicon.ACTIVE_RIDE; engine policy v2 sends the same to the published builds), and
-- the learning's reserved words stay the phone's vocabulary word for word (LearningServerContractTest).
-- Added words: آلية, أرسل, الأصلي, الترجمة, العميل, النص, رسالة, هذه.

create or replace function private.reserved_words() returns text[]
language sql immutable as $$
    select array['$','accept','arrived','at','away','cancel','card','cash','confirm','coupon','credit','discount','earn','economy','end','in','jod','km','lite','location','m','mada','mastercard','meter','mi','min','mins','mn','money','navigate','net','offer','online','picking','pickup','progress','promo','reject','ride','rule','sar','standard','take','visa','wallet','you''re','آلية','أرسل','أنت','إلغاء','إلى','إنهاء','إيكونومي','ائتمان','استلام','الأصلي','الإتجاهات','الإقلاع','الاتجاهات','الانطلاق','الترجمة','التوصيل','الطلب','العرض','العميل','الغاء','القبول','المشوار','النص','الى','انهاء','بطاقة','بعيد','تأكيد','جارٍ','خصم','د.أ','دقائ','دقائق','دقيقة','دقيقه','دوج','دينار','ر.س','رسالة','رفض','ريال','ستاندرد','شرط','صافي','عرض','في','فيزا','قبول','قتصل','قريب','قواعد','كاش','كم','لايت','م','متر','متصل','محفظة','مستلام','معدل','مواعد','موافق','نقد','نقدي','نقطة','هذه','وصلت','يبعد','يبعُد','₡','⃁','﷼']::text[]
$$;
