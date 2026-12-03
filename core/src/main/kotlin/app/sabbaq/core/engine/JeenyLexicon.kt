package app.sabbaq.core.engine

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
    val accept: Rx = anyOf(acceptWords + split(acceptExtra))
    /** A currency word not inside another word: «sar» is in «Al Ansar St 12», «net» in «Internet»; «earnings» still counts. */
    val currency: Rx = notAfterLetter(policy.list("jeeny.currency") + split(currencyExtra))
    val noise: Rx = anyOf(policy.list("jeeny.noise") + split(noiseExtra))
    /**
     * [noise] as whole words, for addresses: «m » cut «M cafe», «min» «Al Yasmin» and «Mina», «عرض» «معرض».
     * Distances and times are caught by [LEADING_DISTANCE] and [time]; the units here need a number before them or stand alone.
     */
    /** [accept] as whole words, for addresses: «عرض» is in «معرض السيارات», «offer» is not in «Offers Mall». */
    val acceptWholeWord: Rx = (acceptWords + split(acceptExtra)).map { it.trim() }.filter { it.isNotEmpty() }
        .let { l -> if (l.isEmpty()) Rx.NOTHING else Rx("(?<![\\p{L}\\p{N}])(?:${l.joinToString("|") { Rx.quote(it) }})(?![\\p{L}\\p{N}])", true) }
    val noiseWord: Rx = (policy.list("jeeny.noise") + split(noiseExtra)).map { it.trim() }.filter { it.isNotEmpty() }
        .partition { it.lowercase() in UNIT_NOISE }.let { (units, words) ->
            val alt = { l: List<String> -> l.joinToString("|") { Rx.quote(it) } }
            val parts = buildList {
                if (words.isNotEmpty()) add("(?<![\\p{L}\\p{N}])(?:${alt(words)})(?![\\p{L}\\p{N}])")
                // Or alone: the map's «mins» bubble with its number hidden under the car (owner's sample).
                if (units.isNotEmpty()) add("\\d\\s*(?:${alt(units)})(?![\\p{L}])|^\\s*(?:${alt(units)})\\s*$")
            }
            Rx(parts.joinToString("|").ifEmpty { "(?!)" }, true)
        }
    // A Latin time word ends there, a plural «s» or the «t» of «mnt» aside: «20 Mina Street» is an address, not 20
    // minutes (audit A1-07). An Arabic word keeps matching its beginning («دقائ» for every form of «دقائق»).
    val time: Rx = timeAfterNumber(policy.list("jeeny.time_words") + split(timeExtra))
    val hasTimeExtra: Boolean = split(timeExtra).isNotEmpty()
    val timeHints: List<String> = policy.list("jeeny.time_hints").map { it.lowercase() }
    // A strong accept word starts a word (audit 12 §2.1): «مقبول» (accepted, a status) and «Accepted» / «Acceptance rate»
    // held «قبول» / «accept» and were taken for the accept button. Arabic may carry its «ال» («القبول»), Latin is whole.
    val strongAccept: Rx = strongWordsOf(strongWords)
    // A Latin word whole («No rejection penalty» is no reject control, audit 08 UPG-01.3); Arabic anywhere, «الرفض» too.
    val reject: Rx = latinWholeOf(policy.list("jeeny.reject"))
    val rule: Rx = anyOf(policy.list("jeeny.rule"))
    // As whole words: «Online Store» in an address is no online status screen (audit N-2).
    val online: Rx = wholeWordsOf(policy.list("jeeny.online"))
    val activeRide: Rx = anyOf(policy.list("jeeny.active_ride"))
    /** A distance or time unit right after a number: «م» is in «الإجمالي 25 ريال», «m» in «Exit 5 Mall». */
    val unit: Rx = unitAfterNumber(policy.list("jeeny.unit"))
    val card: Rx = paymentWords(policy.list("jeeny.card"))
    val cash: Rx = paymentWords(policy.list("jeeny.cash"))
    val network: Rx = anyOf(policy.list("jeeny.network"))

    /** Index of the accept word in [lower] (privacy-safe telemetry), explicit words first, or -1. */
    fun acceptWordIndex(lower: String): Int {
        val lowered = acceptWords.map { it.lowercase() }
        return strongWords.firstOrNull { it.lowercase() in lower }?.let { lowered.indexOf(it.lowercase()) }?.takeIf { it >= 0 }
            ?: lowered.indexOfFirst { it in lower }
    }

    companion object {
        val ACCEPT = listOf("accept", "موافق", "مواعد", "offer", "عرض", "confirm", "تأكيد", "take", "استلام", "قبول")
        // A rate line carries the accept word and is no control: «Acceptance rate 92%», «نسبة القبول» (audit 08 UPG-01).
        val RULE_WORDS = listOf("rule", "قواعد", "شرط", "معدل القبول", "نسبة القبول", "acceptance", "معدل الرفض", "rejection rate")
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

        /**
         * Explicit accept words. On a screen that also shows a trip phrase only these make an accept
         * control: trip screens carry "عرض الاتجاهات" / confirm-pickup buttons whose words ("عرض",
         * "تأكيد", "استلام") are in [ACCEPT] too (field session 2026-10-29).
         */
        val STRONG_ACCEPT = listOf("قبول", "accept")

        // SAR/JOD in any case but never inside a word («Al Ansar 12» is no fare), and the currency written as a word
        // («25.50 ريال», «2.750 دينار»): the time-and-fare line and the notification read them too (audit M-3).
        private const val CURRENCY_MARKS = "\\$|(?<!\\p{L})(?:[Jj][Oo][Dd]|[Ss][Aa][Rr])(?!\\p{L})|د\\.أ|د\\.ا|د\\.|﷼|ر\\.س|⃁|ريال|دينار"
        /** An amount: thousands grouped by commas («1,500», «1,250.50»), else a decimal point or a decimal comma (audit A1-07). */
        private const val AMOUNT = "\\d{1,3}(?:,\\d{3})+(?:[\\.٫]\\d{1,2})?(?!\\d)|\\d+(?:[\\.٫]\\d+|,\\d{1,2}(?!\\d))?"
        /** Amount next to a currency mark; case-sensitive like the reference engine. */
        val PRICE: Rx = Rx(
            "(?:$CURRENCY_MARKS)\\s*($AMOUNT)|($AMOUNT)\\s*(?:$CURRENCY_MARKS)",
        )
        private val FIRST_NUMBER: Rx = Rx(AMOUNT)

        /** An amount as written, decimal point, Arabic decimal or decimal comma, to a number. */
        fun amount(raw: String?): Double? {
            raw ?: return null
            // Thousands commas go; a single comma before one or two digits is the decimal mark.
            val plain = if (THOUSANDS.matches(raw)) raw.replace(",", "") else raw.replace(',', '.')
            return plain.replace('٫', '.').toDoubleOrNull()
        }
        private val THOUSANDS = Regex("^\\d{1,3}(?:,\\d{3})+(?:[.٫]\\d{1,2})?$")

        /** The decimals written in an amount ([amount]'s reading): «25,50» two, «1,500» none (audit A1-08). */
        fun decimalsOf(raw: String?): Int {
            raw ?: return 0
            val plain = if (THOUSANDS.matches(raw)) raw.replace(",", "") else raw.replace(',', '.')
            return plain.replace('\u066b', '.').substringAfter('.', "").length
        }

        /** The first number in [norm] with its decimals, never glued to a currency dot («25.50 ر.س»). */
        fun firstNumber(norm: String): String? = FIRST_NUMBER.first(norm)
        val LEADING_DISTANCE: Rx = Rx("^\\d+([.,٫]\\d+)?\\s*(km|m|mi|كم|متر|م\\s|كيلو)")
        val NUMERIC_ONLY: Rx = Rx("^[\\d.,٫\\s★☆⭐%٪]+$")
        /** Currency words removed before counting an address's letters. */
        val CURRENCY_WORDS: Rx = Rx("ريال|ر\\.س|دينار|sar|jod|sr", true)

        /**
         * The Jordanian dinar has three decimals: «2,750 JOD» is 2.75, which [PRICE] (two decimals after a comma) read
         * as 750. Only next to a dinar mark, so «1,500 SAR» stays as it was.
         */
        private val JOD_PRICE: Rx = Rx(
            "(?:JOD|د\\.أ|د\\.ا|دينار)\\s*(\\d+[.,٫]\\d{3})(?!\\d)|(\\d+[.,٫]\\d{3})(?!\\d)\\s*(?:JOD|د\\.أ|د\\.ا|دينار)", true,
        )

        /** The amount of a dinar price written with three decimals, or null. */
        // Its comma is the decimal mark (three decimals), never a thousands comma.
        fun jodAmount(norm: String): Double? = JOD_PRICE.group(norm, 1, 2)?.replace(',', '.')?.replace('٫', '.')?.toDoubleOrNull()

        /** The amount next to a currency mark ([PRICE]), three-decimal dinars first; null when none is written. */
        fun priceAmount(norm: String): Double? = jodAmount(norm) ?: amount(PRICE.groupNotBlank(norm, 1, 2))

        fun notAfterLetter(words: List<String>): Rx = words.filter { it.isNotEmpty() }.let { l ->
            if (l.isEmpty()) Rx.NOTHING else Rx("(?<!\\p{L})(?:" + l.joinToString("|") { Rx.quote(it) } + ")", true)
        }

        /**
         * A unit right after a number, not followed by a letter. An Arabic unit may end a word («12 كم», «3 كيلومتر»);
         * a Latin one stands alone, plural or not («5 min», «5 mins», «900 m»).
         */
        fun unitAfterNumber(words: List<String>): Rx {
            // «كم» was read as «ك» + the unit «م»; with «م» now alone it is a word of its own, kept even when a remote
            // list leaves it out, or «12 كم» stops being a distance on every phone of that policy.
            val (latin, arabic) = (words + "كم").map { it.trim() }.filter { it.isNotEmpty() }.distinct().partition { w -> w.any { it in 'a'..'z' || it in 'A'..'Z' } }
            val alt = { l: List<String> -> l.joinToString("|") { Rx.quote(it) } }
            // A one-letter Arabic unit («م») only on its own: after other letters it is the end of a word, and
            // «25 مستلام» (a currency word) read as a distance dropped the fare (audit A1-07).
            val (single, longer) = arabic.partition { it.length == 1 }
            val parts = buildList {
                if (longer.isNotEmpty()) add("${Rx.ARABIC}*(?:${alt(longer)})")
                if (single.isNotEmpty()) add("(?:${alt(single)})")
                if (latin.isNotEmpty()) add("(?:${alt(latin)})s?")
            }
            if (parts.isEmpty()) return Rx.NOTHING
            return Rx("\\d\\s*(?:" + parts.joinToString("|") + ")(?!\\p{L})", true)
        }

        /** The minutes before a time word ([time]); no words match nothing (an empty list matched every number). */
        fun timeAfterNumber(words: List<String>): Rx {
            val l = words.map { it.trim() }.filter { it.isNotEmpty() }
            if (l.isEmpty()) return Rx.NOTHING
            val alt = l.joinToString("|") { w ->
                if (w.any { it in 'a'..'z' || it in 'A'..'Z' }) Rx.quote(w) + "(?:s|t)?(?!\\p{L})" else Rx.quote(w)
            }
            return Rx("(?<!\\d)(\\d+)\\s*(?:$alt)", true)
        }

        /** Any of [words] anywhere in a text. No words match nothing: an empty pattern matched every text. */
        fun anyOf(words: List<String>): Rx = words.filter { it.isNotEmpty() }.let { l ->
            if (l.isEmpty()) Rx.NOTHING else Rx(l.joinToString("|") { Rx.quote(it) }, true)
        }

        /** [words] each at the start of a word: Latin whole, Arabic with an optional «ال» and any ending. */
        fun strongWordsOf(words: List<String>): Rx = words.filter { it.isNotEmpty() }.let { l ->
            if (l.isEmpty()) Rx.NOTHING else Rx(l.joinToString("|") { w ->
                if (w.any { it in 'a'..'z' || it in 'A'..'Z' }) Rx.WORD_START + Rx.quote(w) + Rx.WORD_END else Rx.WORD_START + "(?:ال)?" + Rx.quote(w)
            }, true)
        }

        /** Latin [words] as whole words, the others anywhere in a text (an Arabic word keeps its «ال» and suffixes). */
        fun latinWholeOf(words: List<String>): Rx = words.filter { it.isNotEmpty() }.let { l ->
            if (l.isEmpty()) Rx.NOTHING else Rx(l.joinToString("|") { w ->
                if (w.any { it in 'a'..'z' || it in 'A'..'Z' }) Rx.WORD_START + Rx.quote(w) + Rx.WORD_END else Rx.quote(w)
            }, true)
        }

        /** [words] as whole words, any case: no letter or digit right before or after. */
        fun wholeWordsOf(words: List<String>): Rx = words.filter { it.isNotEmpty() }.let { l ->
            if (l.isEmpty()) Rx.NOTHING else Rx(Rx.WORD_START + "(?:" + l.joinToString("|") { Rx.quote(it) } + ")" + Rx.WORD_END, true)
        }

        fun split(csv: String): List<String> = csv.split(*DecisionEngine.LIST_SEPARATORS).map { it.trim() }.filter { it.isNotEmpty() }

        /**
         * Payment words (production 2026-11-24): a Latin word only as a word of its own, never inside a view name or
         * another word. Jeeny 24.1 labels its offer card «ride_offer_card_earnings»; the published builds found «card» in
         * it on every offer, and a cash-only driver's offers were all refused as «not cash» (93 in 30 days, 2 drivers).
         * The reader no longer reads element names as text (1ef9154); this keeps a word inside any other text («discard»,
         * «cashback») from deciding the payment too. An Arabic word may carry the prefixes Arabic writes onto it
         * («بالبطاقة», «والنقد») and an adjective's ending («نقدًا», «نقدي», «الائتمانية»), never another word's letters:
         * «نقدم لك مكافأة» is no cash offer (audit 08 UPG-01).
         */
        fun paymentWords(words: List<String>): Rx = words.filter { it.isNotEmpty() }.let { l ->
            if (l.isEmpty()) Rx.NOTHING else Rx(l.joinToString("|") { w ->
                if (w.any { it in 'a'..'z' || it in 'A'..'Z' }) "(?<![A-Za-z0-9_])" + Rx.quote(w) + "(?![A-Za-z0-9_])"
                else "(?<![\\p{L}\\p{N}])$AR_PREFIX" + Rx.quote(w) + "$AR_ENDING(?![\\p{L}\\p{N}])"
            }, true)
        }

        private const val COIN = "\uD83E\uDE99"
        private const val MONEY_BAG = "\uD83D\uDCB0"
        private const val BANKNOTE = "\uD83D\uDCB5"
        private const val AR_PREFIX = "(?:[وف]?(?:[بكل]?ال|لل|[بكل])?)"
        private const val AR_ENDING = "(?:اً|ًا|ا|ية|يه|ي|ات)?"

        /** Arabic-Indic digits to Latin, the only digit folding the reference engine applies. */
        fun latinDigits(raw: String): String {
            if (raw.isEmpty()) return raw
            // The coin and money-bag marks some cards put on a fare (Gemini 279 #41): noise, not part of its number.
            val s = if ('\uD83D' in raw || '\uD83E' in raw) raw.replace(COIN, "").replace(MONEY_BAG, "").replace(BANKNOTE, "") else raw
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

