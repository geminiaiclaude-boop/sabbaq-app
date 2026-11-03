# سجل ترحيلات الإنتاج

كل ترحيل يُطبَّق على مشروع الإنتاج `rxioktlmecdpuyokyatl` يُسجَّل هنا: التاريخ، ومن أذن، وبصمة الملف، وما تحقق منه بعد التطبيق.

| الترحيل | التاريخ (UTC) | الإذن | بصمة SHA-256 (أول 16) | التحقق بعد التطبيق |
|---|---|---|---|---|
| `0020_admin_console.sql` | 2026-10-31 | المالك («اكمل … 4») | `f5656a3533d518f7` | الدوال التسع موجودة؛ التنفيذ لـ `authenticated` فقط (لا `anon`)؛ الفهرسان الجزئيان موجودان؛ `admin_driver_rows` على البيانات الحقيقية: 12 سائقًا (5 مشترك، 1 تجربة، 3 منتهٍ، 3 بلا اشتراك؛ 1 يراقب الآن، 5 غير متصل، 6 لم يتصل)؛ المعجم المشترك لم يتغير (النسخة 0، `accept_ids` فارغة). |
| `0021_review_fixes.sql` | 2026-10-31 | المالك («رحل وادمج وابني») | `238ea24fdb1812eb` | نُفّذ داخل `begin`/`commit`؛ `url_encode` يرمّز العربية والمسافة؛ `zone_country('')` = SA؛ `redeem_code` يفحص `redeemed_at` ولا كود يتيم غير ملغى؛ `geocode_resolve` يرفض غير المؤهل؛ سياسة `app_config` = `config_admin_read` فقط؛ لا سياسة إدراج على المعايرة؛ الفهارس الأربعة، ومحفّزات التدقيق السبعة، ومهمة `purge_geocode_cache`؛ لا دالة في `private` ينفذها `authenticated`، ولا سياسة أو عرض أو دالة غير معرّفة يعتمد عليها. |

الترحيلات 0001–0019 طُبّقت قبل إنشاء هذا السجل (آخرها 0018 و0019 في 2026-10-30).
| `0022_zone_policy_cities.sql` | 2026-11-03 | المالك («رحل كل الترحلات الموجلة») | `4b7edf714257babc` | مع 0023 و0024 في معاملة واحدة `begin`/`commit` (نجحت)؛ `zones_ok` يقبل مدينة ونوع `airport` ويرفض نوع `mall`. |
| `0023_manual_accept_learning.sql` | 2026-11-03 | المالك (نفسه) | `1decdf4fe851956d` | العمود `confirmed_by_manual` موجود؛ `learn_from_fleet` يقرأ عيّنات `manual_`. |
| `0024_driver_activity_counts.sql` | 2026-11-03 | المالك (نفسه) | `11ddc3ba14ee2982` | `private.driver_activity` موجودة وغير متاحة لـ`authenticated`؛ نشاط سائق حقيقي 24 ساعة: 5 طلبات من 24 قراءة شاشة (4 مرفوضة، 1 مطابقة، 1 مؤكدة)؛ `admin_driver_rows` يقرأ نبضة الجهاز فقط (`act=`): 1 يراقب، 2 متصل، 3 غير متصل، 9 لم يتصل؛ `admin_driver_detail` يعيد `conditions`. |
| `0025_media_bucket.sql` | 2026-11-03 | المالك («رحل») | `9c3bdfa9b0b57ffc` | الحاوية `media` عامة، `video/mp4` فقط، 25 م.ب. |
| `0026_instant_push.sql` | 2026-11-03 | المالك («رحل وانشئ مشروع للاشعار الفوري») | `352373b3a027b491` | داخل `begin`/`commit`؛ الجدولان `push_tokens` و`push_queue`، والمحفّزان `driver_notifications_push` و`drivers_push`، و`register_push_token` لـ`authenticated` فقط (لا `anon`)، ومهمة `purge_push_queue`. |
| `0027_enable_pg_net.sql` | 2026-11-03 | المالك (نفسه) | `8195a8cf73906c56` | `pg_net` مفعّل؛ دالة Edge `push-send` منشورة من اللوحة (التحقق من JWT مطفأ) وتجيب `no_service_account` حتى يُضاف السر `FCM_SERVICE_ACCOUNT`. السر أُضيف 2026-11-03 (مفتاح `firebase-adminsdk-fbsvc`، حُذف ملفه من الجهاز)، وتحقق: عنصر `setup_check` في `push_queue` عولج `ok=0/0` (إذن Google صادر، ولا رموز هواتف بعد). |
| `0028_default_zones_sa.sql` | لم يُطبَّق | بانتظار نشر النسخة | — | يُطبَّق مع نشر الـAPK الجديد لا قبله (النسخ الأقدم تطبّق كل مناطق الدولة). |
