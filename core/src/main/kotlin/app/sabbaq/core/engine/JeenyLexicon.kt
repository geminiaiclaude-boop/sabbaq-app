package app.sabbaq.core.engine

import java.util.regex.Pattern

/**
 * The Jeeny screen vocabulary, word for word as the reference engine 1.0.16 ships it
 * (reference engine notes), including its own spellings («قتصل»,
 * «مستلام», «مواعد»). Keyword lists are matched as quoted substrings, case-insensitive with
 * Unicode case folding, exactly like the reference engine; the driver's extra keywords extend them.
 */
class JeenyLexicon(
    acceptExtra: String = "",
    timeExtra: String = "",
    currencyExtra: String = "",
    noiseExtra: String = "",
    /** The administration's engine policy (0031); its default is exactly the lists below. */
    policy: EnginePolicy = EnginePolicy.DEFAULT,
) {
    /** The accept words in their order, for [acceptWordIndex]. */
    private val acceptWords: List<String> = policy.list("jeeny.accept")
    private val strongWords: List<String> = policy.list("jeeny.strong_accept")
    val accept: Pattern = anyOf(acceptWords + split(acceptExtra))
    /** A currency word not inside another word: «sar» is in «Al Ansar St 12», «net» in «Internet»; «earnings» still counts. */
    val currency: Pattern = notAfterLetter(policy.list("jeeny.currency") + split(currencyExtra))
    val noise: Pattern = anyOf(policy.list("jeeny.noise") + split(noiseExtra))
    /**
     * [noise] as whole words, for addresses: «m » cut «M cafe», «min» «Al Yasmin» and «Mina», «عرض» «معرض».
     * Distances and times are caught by [LEADING_DISTANCE] and [time]; the units here need a number before them or stand alone.
     */
    /** [accept] as whole words, for addresses: «عرض» is in «معرض السيارات», «offer» is not in «Offers Mall». */
    val acceptWholeWord: Pattern = (acceptWords + split(acceptExtra)).map { it.trim() }.filter { it.isNotEmpty() }
        .let { l -> if (l.isEmpty()) Pattern.compile("(?!)") else Pattern.compile("(?<![\\p{L}\\p{N}])(?:${l.joinToString("|") { Pattern.quote(it) }})(?![\\p{L}\\p{N}])", FLAGS) }
    val noiseWord: Pattern =(policy.list("jeeny.noise") + split(noiseExtra)).map { it.trim() }.filter { it.isNotEmpty() }
        .partition { it.lowercase() in UNIT_NOISE }.let { (units, words) ->
            val alt = { l: List<String> -> l.joinToString("|") { Pattern.quote(it) } }
            val parts = buildList {
                if (words.isNotEmpty()) add("(?<![\\p{L}\\p{N}])(?:${alt(words)})(?![\\p{L}\\p{N}])")
                // Or alone: the map's «mins» bubble with its number hidden under the car (owner's sample).
                if (units.isNotEmpty()) add("\\d\\s*(?:${alt(units)})(?![\\p{L}])|^\\s*(?:${alt(units)})\\s*$")
            }
            Pattern.compile(parts.joinToString("|").ifEmpty { "(?!)" }, FLAGS)
        }
    val time: Pattern = Pattern.compile(
        "(?<!\\d)(\\d+)\\s*(?:" + (policy.list("jeeny.time_words") + split(timeExtra)).joinToString("|") { Pattern.quote(it) } + ")",
        FLAGS,
    )
    val hasTimeExtra: Boolean = split(timeExtra).isNotEmpty()
    val timeHints: List<String> = policy.list("jeeny.time_hints").map { it.lowercase() }
    val strongAccept: Pattern = anyOf(strongWords)
    val reject: Pattern = anyOf(policy.list("jeeny.reject"))
    val rule: Pattern = anyOf(policy.list("jeeny.rule"))
    val online: Pattern = anyOf(policy.list("jeeny.online"))
    val activeRide: Pattern = anyOf(policy.list("jeeny.active_ride"))
    /** A distance or time unit right after a number: «م» is in «الإجمالي 25 ريال», «m» in «Exit 5 Mall». */
    val unit: Pattern = unitAfterNumber(policy.list("jeeny.unit"))
    val card: Pattern = anyOf(policy.list("jeeny.card"))
    val cash: Pattern = anyOf(policy.list("jeeny.cash"))
    val network: Pattern = anyOf(policy.list("jeeny.network"))

    /** Index of the accept word in [lower] (privacy-safe telemetry), explicit words first, or -1. */
    fun acceptWordIndex(lower: String): Int {
        val lowered = acceptWords.map { it.lowercase() }
        return strongWords.firstOrNull { it.lowercase() in lower }?.let { lowered.indexOf(it.lowercase()) }?.takeIf { it >= 0 }
            ?: lowered.indexOfFirst { it in lower }
    }

    companion object {
        const val FLAGS = Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE

        val ACCEPT = listOf("accept", "موافق", "مواعد", "offer", "عرض", "confirm", "تأكيد", "take", "استلام", "قبول")
        val RULE_WORDS = listOf("rule", "قواعد", "شرط", "معدل القبول")
        val REJECT = listOf("reject", "رفض")
        val CURRENCY_SAR = listOf("sar", "﷼", "₡", "net", "earn", "⃁", "مستلام", "ريال", "ر.س", "صافي")
        val CURRENCY_JOD = listOf("jod", "دوج", "دينار", "مستلام")
        val NOISE = listOf(
            "economy", "إيكونومي", "standard", "ستاندرد", "lite", "لايت", "accept", "موافق", "reject", "رفض",
            "jod", "د.أ", "$", "mins", "min", "دقيقة", "دقائق", "يبعد", "يبعُد", "قبول", "عرض", "الطلب", "العرض",
            "km", "كم", "meter", "متر", "m ", "mi ", "cash", "نقدي", "card", "بطاقة", "wallet", "محفظة",
            "promo", "خصم", "discount", "coupon",
        )
        val ONLINE = listOf("online", "قتصل", "you're online", "أنت متصل")
        /** Noise words that are units: in an address they only count after a number («903 m», not «M cafe»). */
        private val UNIT_NOISE = setOf("m", "mi", "km", "كم", "meter", "متر", "min", "mins", "دقيقة", "دقائق")
        val UNIT_WORDS = listOf("km", "m", "م", "متر", "meter", "min", "دقيقة", "دقائق")
        val ACTIVE_RIDE = listOf(
            "arrived at pickup", "cancel ride", "end ride", "navigate", "picking", "pickup location", "in progress",
            "وصلت إلى نقطة الانطلاق", "وصلت الى نقطة الانطلاق", "وصلت إلى نقطة الإقلاع", "نقطة الانطلاق",
            "إنهاء المشوار", "انهاء المشوار", "إلغاء المشوار", "الغاء المشوار", "عرض الاتجاهات", "عرض الإتجاهات",
            "التوصيل", "في التوصيل", "جارٍ التوصيل",
            // Jeeny 24.1.0's chat with the passenger during a trip (2026-11-17): «عرض الترجمة» read as the accept control
            // and «هتأخر 10 دقائق» as minutes made it an offer. A screen with these is a trip.
            "عرض الترجمة", "عرض النص الأصلي", "أرسل رسالة إلى العميل", "هذه رسالة آلية",
        )
        val NETWORK_ERRORS = listOf(
            "check your network", "check your internet", "check your connection", "no internet",
            "internet connection", "network connection", "no connection", "you're offline", "you are offline",
            "connection lost", "reconnecting", "تحقق من الشبكة", "تحقق من اتصال", "تحقق من الاتصال", "تأكد من اتصال",
            "تاكد من اتصال", "الاتصال بالإنترنت", "الاتصال بالانترنت", "لا يوجد اتصال", "لا يوجد إنترنت",
            "لا يوجد انترنت", "انقطع الاتصال", "جاري إعادة الاتصال", "جاري اعادة الاتصال",
        )
        val CARD = listOf("card", "credit", "visa", "mada", "mastercard", "بطاقة", "ائتمان", "فيزا", "wallet", "محفظة")
        val CASH = listOf("cash", "نقد", "كاش", "money")
        val TIME_WORDS = listOf("mins", "min", "دقائق", "دقيقة", "دقيقه", "دقائ", "mn", "away", "بعيد", "قريب")
        /** Lower-case substrings that make a node worth a time read (Pk.provider). */
        val TIME_HINTS = listOf("min", "دق", "mn", "away", "بعيد", "قريب")

        val RULE: Pattern = anyOf(RULE_WORDS)
        val REJECT_PATTERN: Pattern = anyOf(REJECT)
        val ONLINE_PATTERN: Pattern = anyOf(ONLINE)
        val UNIT_PATTERN: Pattern = anyOf(UNIT_WORDS)
        val ACTIVE_RIDE_PATTERN: Pattern = anyOf(ACTIVE_RIDE)

        /**
         * Explicit accept words. On a screen that also shows a trip phrase only these make an accept
         * control: trip screens carry "عرض الاتجاهات" / confirm-pickup buttons whose words ("عرض",
         * "تأكيد", "استلام") are in [ACCEPT] too (field session 2026-10-29).
         */
        val STRONG_ACCEPT = listOf("قبول", "accept")
        val STRONG_ACCEPT_PATTERN: Pattern = anyOf(STRONG_ACCEPT)

        val NETWORK_PATTERN: Pattern = anyOf(NETWORK_ERRORS)
        val CARD_PATTERN: Pattern = anyOf(CARD)
        val CASH_PATTERN: Pattern = anyOf(CASH)

        private const val CURRENCY_MARKS = "\\$|JOD|SAR|د\\.أ|د\\.ا|د\\.|﷼|ر\\.س|⃁"
        /** Amount next to a currency mark; case-sensitive like the reference engine. */
        val PRICE: Pattern = Pattern.compile(
            "(?:$CURRENCY_MARKS)\\s*(\\d+(?:[\\.٫]\\d+|,\\d{1,2}(?!\\d))?)|(\\d+(?:[\\.٫]\\d+|,\\d{1,2}(?!\\d))?)\\s*(?:$CURRENCY_MARKS)",
        )
        val NON_NUMBER: Pattern = Pattern.compile("[^0-9.,٫]")
        private val FIRST_NUMBER: Pattern = Pattern.compile("\\d+(?:[.٫]\\d+|,\\d{1,2}(?!\\d))?")

        /** An amount as written, decimal point, Arabic decimal or decimal comma, to a number. */
        fun amount(raw: String?): Double? = raw?.replace('٫', '.')?.replace(',', '.')?.toDoubleOrNull()

        /** The first number in [norm] with its decimals, never glued to a currency dot («25.50 ر.س»). */
        fun firstNumber(norm: String): String? = FIRST_NUMBER.matcher(norm).let { if (it.find()) it.group() else null }
        val LEADING_DISTANCE: Pattern = Pattern.compile("^\\d+([.,٫]\\d+)?\\s*(km|m|mi|كم|متر|م\\s|كيلو)")
        val NUMERIC_ONLY: Pattern = Pattern.compile("^[\\d.,٫\\s★☆⭐%٪]+$")
        /** Currency words removed before counting an address's letters. */
        val CURRENCY_WORDS: Pattern = Pattern.compile("(?i)ريال|ر\\.س|دينار|sar|jod|sr")

        /**
         * The Jordanian dinar has three decimals: «2,750 JOD» is 2.75, which [PRICE] (two decimals after a comma) read
         * as 750. Only next to a dinar mark, so «1,500 SAR» stays as it was.
         */
        private val JOD_PRICE: Pattern = Pattern.compile(
            "(?:JOD|د\\.أ|د\\.ا|دينار)\\s*(\\d+[.,٫]\\d{3})(?!\\d)|(\\d+[.,٫]\\d{3})(?!\\d)\\s*(?:JOD|د\\.أ|د\\.ا|دينار)", FLAGS,
        )

        /** The amount of a dinar price written with three decimals, or null. */
        fun jodAmount(norm: String): Double? = JOD_PRICE.matcher(norm).let { m ->
            if (m.find()) amount(m.group(1) ?: m.group(2)) else null
        }

        /** The amount next to a currency mark ([PRICE]), three-decimal dinars first; null when none is written. */
        fun priceAmount(norm: String): Double? = jodAmount(norm) ?: PRICE.matcher(norm).let { m ->
            if (m.find()) amount(m.group(1)?.takeIf { it.isNotBlank() } ?: m.group(2)) else null
        }

        fun notAfterLetter(words: List<String>): Pattern = words.filter { it.isNotEmpty() }.let { l ->
            if (l.isEmpty()) Pattern.compile("(?!)") else Pattern.compile("(?<!\\p{L})(?:" + l.joinToString("|") { Pattern.quote(it) } + ")", FLAGS)
        }

        /**
         * A unit right after a number, not followed by a letter. An Arabic unit may end a word («12 كم», «3 كيلومتر»);
         * a Latin one stands alone, plural or not («5 min», «5 mins», «900 m»).
         */
        fun unitAfterNumber(words: List<String>): Pattern {
            val (latin, arabic) = words.map { it.trim() }.filter { it.isNotEmpty() }.partition { w -> w.any { it in 'a'..'z' || it in 'A'..'Z' } }
            val alt = { l: List<String> -> l.joinToString("|") { Pattern.quote(it) } }
            val parts = buildList {
                if (arabic.isNotEmpty()) add("\\p{IsArabic}*(?:${alt(arabic)})")
                if (latin.isNotEmpty()) add("(?:${alt(latin)})s?")
            }
            if (parts.isEmpty()) return Pattern.compile("(?!)")
            return Pattern.compile("\\d\\s*(?:" + parts.joinToString("|") + ")(?!\\p{L})", FLAGS)
        }

        /** Any of [words] anywhere in a text. No words match nothing: an empty pattern matched every text. */
        fun anyOf(words: List<String>): Pattern = words.filter { it.isNotEmpty() }.let { l ->
            if (l.isEmpty()) Pattern.compile("(?!)") else Pattern.compile(l.joinToString("|") { Pattern.quote(it) }, FLAGS)
        }

        fun split(csv: String): List<String> = csv.split(',').map { it.trim() }.filter { it.isNotEmpty() }

        /** Arabic-Indic digits to Latin, the only digit folding the reference engine applies. */
        fun latinDigits(s: String): String {
            if (s.isEmpty()) return s
            val sb = StringBuilder(s.length)
            for (ch in s) when {
                ch in '٠'..'٩' -> sb.append('0' + (ch - '٠'))
                ch in '۰'..'۹' -> sb.append('0' + (ch - '۰'))
                // Bidi controls Android puts between Arabic words and numbers: invisible, and they
                // break «\\s*» between a number and its unit.
                ch in '\u200B'..'\u200F' || ch == '\u061C' || ch in '\u202A'..'\u202E' || ch in '\u2066'..'\u2069' || ch == '\uFEFF' -> Unit
                else -> sb.append(ch)
            }
            return sb.toString()
        }
    }
}

internal fun Pattern.found(input: String): Boolean = matcher(input).find()
