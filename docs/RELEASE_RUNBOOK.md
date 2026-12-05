# دليل الإصدار الثابت — من الاختبارات إلى السائقين

> الإجراء الوحيد المعتمد لإخراج نسخة سبّاق (المالك 2026-11-04: «وثّق كل شيء ليكون ثابتًا في المستقبل»).
> اتبعه حرفيًا بالترتيب، ولا تبحث عن طريقة أخرى. كل خطوة لها شرط نجاح يُتحقق منه قبل التالية.

## 0. ما يجب معرفته قبل البدء

- **المستودع:** `geminiaiclaude-boop/sabbaq-app` (الـremote المحلي `gemini`). يُعمل على فرع واحد مفتوح (`fix/batch-N`) وطلب دمج واحد إلى `main`.
- **الإذن:** الدمج والبناء والنشر للسائقين كلها بكلمة المالك الحرفية («ادمج»، «ابنِ»، «انشر»). كلمة «شغّل الاختبارات» تكفي للدفع وتشغيل CI فقط.
- **دقائق GitHub ومساحته على المستودع الخاص منتهية** (منذ 2026-10-27، والمساحة تُحسب متوسطًا شهريًا). لذلك **كل جولة CI تبدأ بجعل المستودع عامًا** ولا تُعاد أبدًا على المستودع الخاص. لا تنتظر تجدد الحصة.
- **مفتاح التوقيع في أسرار GitHub فقط.** لا يُبنى إصدار محليًا، ولا Gradle على خادم المالك.
- **دورة الاختبارات (المالك):** شغّل ← نجحت: ادمج وابنِ ← فشلت: ابحث عن السبب في الكود وأصلحه إصلاحًا إنتاجيًا (لا تُضعف الاختبار) وأعد الجولة. حتى تنجح.

## 1. قبل الدفع (محليًا، نحو 10 دقائق)

أمر واحد يشغّل كل ما يلي حتى نهايته ويطبع كل الأخطاء معًا (لا يتوقف عند أول فشل): `bash scripts/run_all_checks.sh`.

```bash
bash scripts/core_engine_test.sh        # يجب: OK (N tests)
bash scripts/app_compile_check.sh       # يجب: صفر سطور "error:" ورمز الخروج 0 (1 = فشلت ترجمة وحدة)
bash scripts/app_unit_test.sh           # يجب: OK (N tests)
python scripts/resource_check.py        # يجب: 0 problem(s)
# إن لُمس supabase/: اختبارات قاعدة البيانات (MAINTAINERS_HANDBOOK §6) يجب: DB TESTS OK
```

أخطاء lint التي أسقطت CI سابقًا ولا تكشفها الفحوص المحلية — افحصها يدويًا قبل الدفع:
- `SuspiciousIndentation`: سطر بعد `if (...) عبارة` بمسافة بادئة أعمق.
- `ByteOrderMark`: حرف `U+FEFF` حرفيًا داخل ملف؛ اكتبه `"\uFEFF"`.
- ملفات `app/src/androidTest` لا تُترجم محليًا؛ راجعها بعناية. وهي في وحدة تطبيق السائق، فلا ترى إلا ما هو عام في الكود المشترك (`client`): رمز `internal` تستعمله يُسقط CI.

## 2. فحص الأسرار ثم جعل المستودع عامًا

```bash
git fetch gemini
# لا شيء خارج المفاتيح العامة المعروفة (sb_publishable_…، FIREBASE_API_KEY في config/public-backend.properties):
git grep -I -n -E 'BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY|"private_key"|sb_secret_|eyJhbGciOi[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{40,}|ghp_|github_pat_|AKIA' $(git rev-list --all)
git log --all --name-only --format= | grep -iE '\.(jks|keystore|p12|pem|env)$|google-services\.json|service.?account'
gh repo edit geminiaiclaude-boop/sabbaq-app --visibility public --accept-visibility-change-consequences
```

النتيجة المعروفة حتى 2026-11-04: نظيف (كلمة مرور قديمة في تاريخ ملف workflow تخص مفتاحًا تجريبيًا مؤقتًا أُلغي، ليست سرًا).

## 3. الدفع وطلب الدمج وانتظار CI

```bash
git push -u gemini fix/batch-N
gh pr create -R geminiaiclaude-boop/sabbaq-app --base main --head fix/batch-N --title "…" --body "…"   # مرة واحدة للفرع
gh run list -R geminiaiclaude-boop/sabbaq-app --branch fix/batch-N --limit 1      # رقم الجولة
gh run view <id> -R geminiaiclaude-boop/sabbaq-app --json status,conclusion,jobs \
  -q '.status+" "+.conclusion, (.jobs[]|.name+": "+.status+" "+.conclusion)'
```

- لا تدفع شيئًا أثناء جولة جارية؛ الدفع يُلغي الجولة الجارية ويبدأ من الصفر.
- الجولة الكاملة نحو 20 دقيقة: قاعدة البيانات، ثم اختبارات الوحدات وlint (~12 د)، ثم شاشات المحاكي (flows وscreens).
- عند الفشل: `gh run view <id> --log-failed`؛ لاختبار المحاكي نزّل تقريره:
  `gh run download <id> -R … -p '*flows*'` واقرأ `instrumentation.txt` («There was 1 failure»).
- راقب بدورات قصيرة في المقدمة (أمر انتظار حتى 9 دقائق)، لا بمهام خلفية طويلة: الخادم يقتل المهام الخلفية عند ضغط الذاكرة.

## 4. الدمج والبناء الموقّع

```bash
gh pr merge <رقم> -R geminiaiclaude-boop/sabbaq-app --merge
gh run list -R geminiaiclaude-boop/sabbaq-app --branch main --limit 1     # جولة main: "Build signed release APK and AAB" يجب success (~5 د)
gh repo edit geminiaiclaude-boop/sabbaq-app --visibility private --accept-visibility-change-consequences   # فورًا بعد نجاح البناء
```

ثم التنزيل وبيانات النسخة:

```bash
D=<scratchpad>/release-<sha7>; gh run download <main-run-id> -R geminiaiclaude-boop/sabbaq-app -p 'sabbaq-release-apk-*' -D $D
A=$(find $D -name '*.apk'); ls -l "$A"; sha256sum "$A"
"$(find ~/.gradle -name 'aapt2*.exe' | head -1)" dump badging "$A" | head -1    # versionCode و versionName
```

**حفظ كل نسخة مبنية فورًا (المالك 2026-12-01؛ ضاعت 2.0.4-20261114.2044 من مجلد مؤقت بعد أن أُرسلت للتجربة):** لحظة تنزيل أي APK من CI أو إرساله للمالك، يُنسخ إلى المكانين ويُسجَّل سطر في `docs/RELEASES.md`، ولا يبقى في مجلد مؤقت وحده:

```bash
cp "$A" /c/Tools/sabbaq-<versionName>.apk
R=/c/GoldSystem/tools/rclone/rclone.exe; C=/c/GoldSystem/secrets/rclone/rclone.conf
$R --config $C copy /c/Tools/sabbaq-<versionName>.apk gdrive:Recovery-Kit/apk/ && $R --config $C check /c/Tools/sabbaq-<versionName>.apk gdrive:Recovery-Kit/apk/ --one-way
```

`docs/RELEASES.md` هو المرجع الوحيد لـ«آخر نسخة مبنية»: لكل نسخة اسمها ورقمها وبصمتها وحجمها ومكاناها وحالتها (للتجربة، منشورة، متوقفة). يُقرأ أولًا في أي مهمة إصدار، فلا يُبحث عن نسخة أبدًا.

تطبيق الإدارة (المالك 2026-11-23) يُبنى في الجولة نفسها، ويُنزَّل للمالك وحده؛ **لا يُرفع إلى حاوية `releases` ولا يُنشر من بطاقة الإصدار**. مخرجه يبقى 3 أيام، فيُنزَّل فور نجاح البناء ويُرسل للمالك ملفًا:

```bash
gh run download <main-run-id> -R geminiaiclaude-boop/sabbaq-app -p 'sabbaq-admin-apk-*' -D $D/admin
# CI uploads it encrypted (audit 25 H-06: the repository is public while CI runs); the key is outside the repository.
python scripts/decrypt_admin_apk.py $(find $D/admin -name '*.apk.cms') --key C:/Tools/sabbaq-ops/admin_apk_key.pem
M=$(find $D/admin -name '*.apk'); ls -l "$M"; sha256sum "$M"
"$(find ~/.gradle -name 'aapt2*.exe' | head -1)" dump badging "$M" | head -1    # package: name='app.sabbaq.admin'
```

يُثبَّت على جوال المدير فقط (يقبل التثبيت من مصدر غير معروف)، ويدخل بحساب مدير. حساب غير مدير، أو مدير أُزيل وهو داخل، يُخرج فورًا مع السبب وتنتهي جلسته على الخادم أيضًا. الدخول بـGoogle فيه يحتاج عميلي Android لـ`app.sabbaq.admin` (docs/SETUP.md).

قبل رفع نسخة السائق: `python scripts/check_driver_apk.py "$A"` يجب `CLEAN` (يشغّله CI أيضًا على الحزمة المبنية).

**قبل نشر نسخة السائق:** يثبّت المالك تطبيق الإدارة الموقّع على جواله ويدخل به ويفتح الأقسام (السائقون، المدفوعات، الإحصائيات، المحرك عن بعد). نسخة السائق الجديدة بلا لوحة إدارة، فلا تُنشر حتى يعمل تطبيق الإدارة على جوال حقيقي، ويُبقي المالك على جواله النسخة السابقة من تطبيق السائق حتى ذلك.

## 5. الرفع إلى مخزن الإصدارات (بلا مفتاح service_role)

أداة رفع الملفات في المتصفح تقبل أقل من 10 م.ب للاستدعاء، فيُقسَّم الملف ويُدمج داخل الصفحة مع التحقق من البصمة.

1. التقسيم:
   ```bash
   cp "$A" /c/Tools/sabbaq-<versionName>.apk; mkdir -p /c/Tools/apkparts
   python -I -c "d=open(r'C:/Tools/sabbaq-<versionName>.apk','rb').read(); h=len(d)//2
   open(r'C:/Tools/apkparts/part1','wb').write(d[:h]); open(r'C:/Tools/apkparts/part2','wb').write(d[h:])"
   ```
2. افتح `https://supabase.com/dashboard/project/rxioktlmecdpuyokyatl/storage/buckets/releases` ونفّذ في الصفحة:
   ```js
   window.__parts = []; const i = document.createElement('input'); i.type = 'file'; i.id = 'sabbaq-part';
   i.style.cssText = 'position:fixed;top:0;left:0;width:40px;height:20px;opacity:0.01;z-index:99999';
   i.setAttribute('aria-label', 'sabbaq part upload');
   i.addEventListener('change', () => { window.__parts.push(i.files[0]); }); document.body.appendChild(i);
   ```
   (يجب أن يكون الحقل ظاهرًا ولو شفافًا، وإلا لا تجده أداة البحث في الصفحة.)
3. ابحث عن «file input labelled sabbaq part upload»، وارفع `part1` ثم `part2` بأداة رفع الملفات، كلٌّ في استدعاء.
4. ادمج وتحقق ثم سلّم الملف لحقل الرفع الأصلي في الصفحة:
   ```js
   const ps = window.__parts; if (ps.map(p => p.name).join(',') !== 'part1,part2') throw new Error('order');
   const merged = new File(ps, 'sabbaq-<versionName>.apk', {type: 'application/vnd.android.package-archive'});
   const h = Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', await merged.arrayBuffer()))).map(b => b.toString(16).padStart(2, '0')).join('');
   const ok = h === '<sha256>' && merged.size === <bytes>;
   if (ok) { const t = [...document.querySelectorAll('input[type=file]')].find(x => x.id !== 'sabbaq-part');
     const dt = new DataTransfer(); dt.items.add(merged); t.files = dt.files; t.dispatchEvent(new Event('change', {bubbles: true})); }
   'match=' + ok
   ```
5. تحقق من الملف العام (يجب 200 والحجم والبصمة نفسها)، ثم احذف الأجزاء:
   ```bash
   U=https://rxioktlmecdpuyokyatl.supabase.co/storage/v1/object/public/releases/sabbaq-<versionName>.apk
   curl -sI $U | grep -iE "^HTTP|content-length"; curl -s $U | sha256sum; rm -rf /c/Tools/apkparts
   ```

## 6. النشر للسائقين (بكلمة «انشر» فقط، وبعد مراجعة المالك إن طلبها)

في SQL Editor (`/sql/new`)؛ القيمة الحالية أولًا لتُحفظ للتراجع:
```sql
select value::text from public.app_config where key = 'app_update';
```
ثم:
```sql
begin;
insert into public.app_config (key, value, updated_at)
values ('app_update', jsonb_build_object(
  'latest_code', <versionCode>, 'latest_name', '<versionName>',
  'apk_url', 'https://rxioktlmecdpuyokyatl.supabase.co/storage/v1/object/public/releases/sabbaq-<versionName>.apk',
  'apk_sha256', '<sha256>', 'apk_size', <bytes>,
  'notes_ar', '<ملاحظات عربية>', 'notes_en', '<English notes>',
  'published_at', now()), now())
on conflict (key) do update set value = excluded.value, updated_at = now();
insert into public.audit_log (actor, action, target, detail)
values (null, 'publish_app_update', '<versionName>', jsonb_build_object('code', <versionCode>, 'sha256', '<sha256>', 'by', 'owner request via SQL editor'));
commit;
select private.app_update_row()::text;
```
- الهواتف تفحص كل 6 ساعات (`UpdateCheckJob`)، وتنشر إشعار «تحديث سبّاق متاح» مرة لكل نسخة. النشر لا يرسل دفعة فورية.
- **التراجع:** أعد القيمة المحفوظة بـ`update public.app_config set value = '<القديمة>'::jsonb … where key = 'app_update'` مع صف تدقيق يذكر السبب (نُفّذ 2026-11-04 حين طلب المالك المراجعة أولًا).
- «الحد الأدنى» (`min_code`) لا يُرفع إلا بقرار المالك: النسخ الأقدم منه يتوقف فيها النقر.

## 7. صفحة التحميل الثابتة

المستودع `yahooyahoo99/yahooyahoo99.github.io`، الملف `download/index.html`، السطر بعد تعليق `RELEASE`: الرابط والإصدار والحجم. الدفع بحساب `yahooyahoo99` (الحساب النشط `geminiaiclaude-boop` لا يملك صلاحية):
```bash
TOKEN=$(gh auth token -u yahooyahoo99)
git -c credential.helper= -c "http.extraheader=Authorization: Basic $(printf 'x-access-token:%s' "$TOKEN" | base64 -w0)" push origin HEAD:main
curl -s https://yahooyahoo99.github.io/download/ | grep -o 'releases/sabbaq-[^"]*\.apk'   # بعد دقيقة تقريبًا
```

## 8. بعد الإصدار

- `docs/PRODUCTION_MIGRATIONS.md`: كل ترحيل جديد طُبّق قبل النشر.
- راقب «تقرير الإصدارات» في لوحة الإدارة والتليمتري (MAINTAINERS_HANDBOOK §8–9).
- افتح الفرع التالي `fix/batch-N+1` من `main` للعمل القادم.
