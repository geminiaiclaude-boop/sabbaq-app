-- Audit reports 00-11 closure, the tests' first run (2026-11-26): the rule words added to the reader in audit 08
-- («نسبة القبول», «معدل الرفض», «acceptance», «rejection rate») are reserved too, so learning never proposes them
-- (LearningServerContractTest: reserved_words() = ScreenSampler.vocabulary()).
create or replace function private.reserved_words() returns text[]
language sql immutable as $$
    select array['$','accept','arrived','at','away','cancel','card','cash','confirm','coupon','credit','discount','earn','economy','end','in','jod','km','lite','location','m','mada','mastercard','meter','mi','min','mins','mn','money','navigate','net','offer','online','picking','pickup','progress','promo','reject','ride','rule','sar','standard','take','visa','wallet','you''re','آلية','أرسل','أنت','إلغاء','إلى','إنهاء','إيكونومي','ائتمان','استلام','الأصلي','الإتجاهات','الإقلاع','الاتجاهات','الانطلاق','الترجمة','التوصيل','الطلب','العرض','العميل','الغاء','القبول','المشوار','النص','الى','انهاء','بطاقة','بعيد','تأكيد','جارٍ','خصم','د.أ','دقائ','دقائق','دقيقة','دقيقه','دوج','دينار','ر.س','رسالة','رفض','ريال','ستاندرد','شرط','صافي','عرض','في','فيزا','قبول','قتصل','قريب','قواعد','كاش','كم','لايت','م','متر','متصل','محفظة','مستلام','معدل','مواعد','موافق','نقد','نقدي','نقطة','هذه','وصلت','يبعد','يبعُد','₡','⃁','﷼', 'نسبة', 'acceptance', 'الرفض', 'rejection', 'rate']::text[]
$$;
