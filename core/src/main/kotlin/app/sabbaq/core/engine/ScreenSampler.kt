package app.sabbaq.core.engine

/**
 * A redacted structure of one ride-app screen, sent when an offer screen could not be used for a
 * reason other than the driver's conditions, so the reader can be taught the new layout.
 *
 * What leaves the phone: short class name, view-id entry, bounds, clickable/enabled, depth and a
 * redacted text. Text keeps numbers, words the reader already knows and short button labels; any
 * other word becomes a letter-shape token («حي النرجس» → «اا ااااا»), so addresses and names never
 * leave the device. Digit runs of seven or more (phone numbers, IDs), e-mail and link text are
 * dropped; the server rejects any sample that still carries them.
 *
 * The learner needs to read what it must learn (owner, 2026-11-07), so two narrow exceptions keep a
 * new word, only on samples of an offer the reader missed: the label of a Compose button when the
 * accept control was the part missing ([capture] offerLabels), and the one unknown word beside a
 * number when the minutes or the fare were ([redact] besideNumber).
 *
 * Learning samples are verbatim (owner, 2026-11-14: «لا تحجب شي يساعد في تطوير التطبيق»): an offer screen's words,
 * addresses and the ride app's own element names reach the server as they are, so the fleet teaches the readers, the
 * address spellings and the screen profiles. Only what names a person and teaches nothing leaves out: seven digits or
 * more (phones, IDs), e-mail and link text, and the name written before a rating («أحمد 4.9»).
 */
object ScreenSampler {
    const val MAX_NODES = 150
    /** The most a capture takes: the reader's largest node cap (JeenyScreenReader.nodeCap). */
    const val MAX_CAPTURE = 600
    const val MAX_TEXT = 40
    /** A verbatim text's length, as the server accepts it since 0087. */
    const val MAX_VERBATIM_TEXT = 120
    private const val BUTTON_LABEL_MAX = 24
    private const val BUTTON_LABEL_WORDS = 3

    class Node(
        val className: String,
        val viewId: String,
        val bounds: IntArray,
        val clickable: Boolean,
        val enabled: Boolean,
        val text: String?,
        val depth: Int,
        /** The index of the parent node in the sample, -1 for the root or a notification line; never sent. */
        val parent: Int = -1,
        /**
         * The node's description when it also shows a text and the two differ (Gemini 279 #135: «cd»), redacted as the
         * text is; Jeeny's Compose tags (ride_offer_btn_accept) sit there under a visible label.
         */
        val description: String? = null,
    )

    /** [capped]: the screen had more nodes than were captured, so a replay of it may miss the decisive one. */
    class Sample(val nodes: List<Node>, val signature: String, val capped: Boolean = false)

    /** Words the reader knows: the built-in vocabulary plus [extra] (shared lexicon), lowercase. */
    fun vocabulary(extra: Collection<String> = emptyList()): Set<String> =
        (JeenyLexicon.ACCEPT + JeenyLexicon.REJECT + JeenyLexicon.CURRENCY_SAR + JeenyLexicon.CURRENCY_JOD +
            JeenyLexicon.NOISE + JeenyLexicon.ONLINE + JeenyLexicon.UNIT_WORDS + JeenyLexicon.ACTIVE_RIDE +
            JeenyLexicon.CARD + JeenyLexicon.CASH + JeenyLexicon.TIME_WORDS + JeenyLexicon.RULE_WORDS + extra)
            .flatMap { it.lowercase().split(WHITESPACE) }
            .filter { it.isNotBlank() }
            .toSet()

    /**
     * [maxNodes] is [MAX_NODES] by default (what the server stores today); a miss sample may ask for the reader's own
     * cap (JeenyScreenReader.nodeCap) once the server takes it, so a replay sees every node the reader saw.
     */
    fun capture(root: UiNode, known: Set<String>, offerLabels: Boolean = false, besideNumber: Boolean = false, verbatim: Boolean = false,
                maxNodes: Int = MAX_NODES): Sample {
        val sample = captureOnce(root, known, offerLabels, besideNumber, verbatim, maxNodes)
        // A rider's chat is never kept word for word (audit A1-02), nor a trip screen: a live tree read later on a slow
        // thread may show the trip the driver has just taken, with the rider's name (audit A2-06). The same screen again,
        // redacted.
        if (verbatim && (sample.nodes.any { isChatMark(it.viewId) || isChatMark(it.text) || isTripText(it.text) || isTripId(it.viewId) } || chatDescribed(root, maxNodes) || tripIdIn(root, maxNodes))) {
            return captureOnce(root, known, offerLabels, besideNumber, verbatim = false, maxNodes = maxNodes)
        }
        return sample
    }

    /** A Bolt or Petra trip element on the screen itself: the sample keeps no id it does not know (audit 11 UPG-06). */
    private fun tripIdIn(root: UiNode, cap: Int): Boolean {
        val queue = ArrayDeque<UiNode>().apply { addLast(root) }
        var seen = 0
        while (queue.isNotEmpty() && seen++ < cap) {
            val n = queue.removeFirst()
            if (isTripId(runCatching { n.viewId }.getOrNull())) return true
            for (i in 0 until n.childCount) n.child(i)?.let { queue.addLast(it) }
        }
        return false
    }

    /** A chat screen named in a node's description while the node shows a text (the sample keeps the text only). */
    private fun chatDescribed(root: UiNode, cap: Int): Boolean {
        val queue = ArrayDeque<UiNode>().apply { addLast(root) }
        var seen = 0
        while (queue.isNotEmpty() && seen++ < cap) {
            val n = queue.removeFirst()
            if (isChatMark(runCatching { n.description }.getOrNull())) return true
            for (i in 0 until runCatching { n.childCount }.getOrDefault(0)) {
                if (seen + queue.size >= cap) break
                runCatching { n.child(i) }.getOrNull()?.let { queue.addLast(it) }
            }
        }
        return false
    }

    // Bolt's and Petra's trip words and ids too (audit 11 UPG-06): only Jeeny's were known, and a Bolt or Petra trip
    // screen sampled late went out word for word, the rider's name with it.
    private fun isTripText(value: String?): Boolean =
        value != null && value.length <= 60 && (JeenyLexicon.ACTIVE_RIDE.any { value.contains(it, ignoreCase = true) } ||
            BoltScreenReader.ACTIVE_WORDS.any { value.contains(it, ignoreCase = true) } || PetraScreenReader.TRIP_WORDS.any { value.contains(it, ignoreCase = true) })

    private fun isTripId(viewId: String?): Boolean =
        !viewId.isNullOrEmpty() && (BoltScreenReader.ACTIVE_IDS.any { viewId.endsWith(it) } || PetraScreenReader.TRIP_IDS.any { viewId.endsWith(it) })

    private fun isChatMark(value: String?): Boolean = value != null && CHAT_MARKS.any { value.contains(it, ignoreCase = true) }

    /** A node of a person's name (the readers know these ids): its text is shaped whatever the mode (audit A1-02). */
    fun isPersonId(viewId: String): Boolean = viewId.isNotEmpty() && PERSON_IDS.any { viewId.contains(it) }

    private fun captureOnce(root: UiNode, known: Set<String>, offerLabels: Boolean, besideNumber: Boolean, verbatim: Boolean,
                            maxNodes: Int): Sample {
        val cap = maxNodes.coerceIn(1, MAX_CAPTURE)
        var capped = false
        val nodes = ArrayList<Node>()
        val area = if (offerLabels) runCatching { root.bounds() }.getOrNull() else null
        class Item(val node: UiNode, val depth: Int, val onButton: Boolean, val parent: Int)
        val queue = ArrayDeque<Item>()
        queue.addLast(Item(root, 0, false, -1))
        while (queue.isNotEmpty() && nodes.size < cap) {
            val item = queue.removeFirst()
            val node = item.node; val depth = item.depth; val onButton = item.onButton
            // A live node may be recycled under the walk: each read on its own, a failed one read as absent (audit A1-02).
            val rawText = runCatching { node.text?.takeIf { it.isNotBlank() } }.getOrNull()
            val rawDesc = runCatching { node.description?.takeIf { it.isNotBlank() } }.getOrNull()
            val raw = rawText ?: rawDesc
            val extraDesc = rawDesc?.takeIf { rawText != null && it != rawText }
            val b = runCatching { node.bounds() }.getOrNull()
            val button = area != null && b != null && runCatching { isComposeButton(node, b, area) }.getOrDefault(false)
            val className = runCatching { node.className }.getOrNull()
            val viewId = runCatching { node.viewId }.getOrNull().orEmpty().substringAfter(":id/").lowercase()
                .filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }.take(64)
            val clickable = runCatching { node.isClickable }.getOrDefault(false)
            nodes += Node(
                className = className.orEmpty().substringAfterLast('.').filter { it.isLetterOrDigit() && it.code < 128 || it == '.' }.take(40),
                viewId = viewId,
                bounds = if (b == null) intArrayOf(0, 0, 0, 0) else intArrayOf(b.left, b.top, b.right, b.bottom),
                clickable = clickable,
                enabled = runCatching { node.isEnabled }.getOrDefault(true),
                text = when {
                    isPersonId(viewId) -> personText(raw)
                    verbatim -> verbatim(raw)
                    else -> redact(raw, (clickable && isButtonClass(className)) || onButton || button, known, besideNumber)
                },
                depth = depth,
                parent = item.parent,
                description = extraDesc?.let { d ->
                    when {
                        isPersonId(viewId) -> personText(d)
                        verbatim -> verbatim(d)
                        else -> redact(d, (clickable && isButtonClass(className)) || onButton || button, known, besideNumber)
                    }
                },
            )
            val self = nodes.lastIndex
            val children = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until children) {
                if (nodes.size + queue.size >= cap) { capped = true; break }
                runCatching { node.child(i) }.getOrNull()?.let { queue.addLast(Item(it, depth + 1, button, self)) }
            }
        }
        if (verbatim) maskNamesBeforeRatings(nodes)
        return Sample(nodes, signature(nodes), capped || queue.isNotEmpty())
    }

    /**
     * A sample built from a notification's text lines (JeenyNotificationReader), which have no node tree: one node per
     * non-blank line, redacted or kept by the same rules as [capture]. [verbatim] keeps the words so the learner reads the
     * fare word and the ETA unit (the notification carries no rider name); otherwise the lines are redacted. A blank line
     * is dropped, and a line that redacts to nothing becomes a node with no text, as a tree node with no text does.
     */
    fun captureLines(lines: List<String>, known: Set<String>, verbatim: Boolean = false): Sample {
        val nodes = ArrayList<Node>()
        for (line in lines) {
            if (nodes.size >= MAX_NODES) break
            if (line.isBlank()) continue
            val text = if (verbatim) verbatim(line) else redact(line, clickable = false, known = known, besideNumber = true)
            nodes += Node(className = "notif", viewId = "", bounds = intArrayOf(0, 0, 0, 0), clickable = false, enabled = true, text = text, depth = 0)
        }
        if (verbatim) maskNamesBeforeRatings(nodes)
        return Sample(nodes, signature(nodes))
    }

    /**
     * Jeeny's accept control as the fleet's samples show it: a clickable Compose view with no id, wide,
     * short and low on the screen. The offer card around it is too tall, and a list row has an id or
     * another class, so neither passes.
     */
    private fun isComposeButton(node: UiNode, b: app.sabbaq.core.Bounds, area: app.sabbaq.core.Bounds): Boolean {
        if (!node.isClickable || !node.viewId.isNullOrEmpty() || node.className.orEmpty().substringAfterLast('.') != "View") return false
        val width = area.right - area.left
        val height = area.bottom - area.top
        return b.right - b.left >= width * 0.6 && b.bottom - b.top <= height * 0.15 && b.centerY >= area.top + height * 0.65
    }

    /** Verbatim labels only on button-type views: a clickable row may carry a rider's name. */
    fun isButtonClass(className: String?): Boolean =
        className.orEmpty().substringAfterLast('.').let { it.endsWith("Button") || it.endsWith("Chip") }

    /**
     * The redacted text of one node, or null when nothing is left. [clickable] means a button-type
     * control (see [isButtonClass]). Seven or more digits in the whole text, separators ignored
     * ("055 123 4567"), mean a phone or ID: every digit is then masked.
     */
    /** A person's name node: every word shaped, digits masked; null when nothing is left. */
    private fun personText(raw: String?): String? {
        val text = JeenyLexicon.latinDigits(raw.orEmpty()).replace(WHITESPACE, " ").trim()
        if (text.isEmpty()) return null
        return text.split(' ').joinToString(" ") { w -> shape(w).map { if (it.isDigit()) '#' else it }.joinToString("") }.trim().ifEmpty { null }
    }

    /** An e-mail, a link or a short link («wa.me/…», «t.me/…», «bit.ly/…»): dropped from every sample (audit A1-02). */
    fun isAddressWord(word: String): Boolean =
        '@' in word || word.contains("http", ignoreCase = true) || word.startsWith("www.", ignoreCase = true) || LINK.found(word)

    fun redact(raw: String?, clickable: Boolean, known: Set<String>, besideNumber: Boolean = false): String? {
        val text = JeenyLexicon.latinDigits(raw.orEmpty()).replace(WHITESPACE, " ").trim()
        if (text.isEmpty()) return null
        val words = text.split(' ')
        val label = clickable && words.size <= BUTTON_LABEL_WORDS && text.length <= BUTTON_LABEL_MAX && text.none { it.isDigit() }
        val kept = if (besideNumber && text.length <= BUTTON_LABEL_MAX) wordBesideNumber(words, known) else -1
        val out = words.mapIndexedNotNull { index, word ->
            when {
                isAddressWord(word) -> null
                label || index == kept || word.lowercase() in known -> word
                else -> shape(word)
            }
        }.joinToString(" ").trim()
        val masked = if (out.count { it.isDigit() } >= MAX_DIGITS) out.map { if (it.isDigit()) '#' else it }.joinToString("") else out
        return masked.take(MAX_TEXT).trim().ifEmpty { null }
    }

    /** The index of the only unknown word in a short text, when it touches a number; or -1. */
    private fun wordBesideNumber(words: List<String>, known: Set<String>): Int {
        if (words.size > BESIDE_NUMBER_WORDS) return -1
        val unknown = words.indices.filter { !NUMBER.matches(words[it]) && words[it].lowercase() !in known }
        val i = unknown.singleOrNull() ?: return -1
        if (words[i].lowercase() in PLACE_WORDS) return -1
        if (GLUED_TO_NUMBER.matches(words[i])) return i
        if (words[i].none { it.isLetter() } || words[i].any { it.isDigit() }) return -1
        // A name comes before a rating («أحمد 4.9», «أحمد 5») and a street before its number, so a word before a
        // number is kept only before an amount of money; a unit otherwise follows its number.
        return if (words.getOrNull(i - 1)?.let(NUMBER::matches) == true && words[i - 1].none { it == '.' || it == ',' || it == '٫' } ||
            words.getOrNull(i - 1)?.let(MONEY::matches) == true || words.getOrNull(i + 1)?.let(MONEY::matches) == true) i else -1
    }

    /**
     * A learning sample's text as the screen shows it, or null when nothing is left: e-mail and link words dropped, the
     * name before a rating masked, and every digit masked when the text holds seven or more (a phone or an ID).
     */
    fun verbatim(raw: String?): String? {
        val text = JeenyLexicon.latinDigits(raw.orEmpty()).replace(WHITESPACE, " ").trim()
        if (text.isEmpty()) return null
        val words = text.split(' ').filterNot(::isAddressWord)
        // A separator between a name and its rating («أحمد - 5», «Sara • 4.9») is no word of the name or the rating, and
        // a trip count after the rating («4.9 ★ (120)», «4.9 (45 رحلة)») hid the rating, so the name went out as it was
        // (audit M-10): it is set aside as the rating's own tail.
        val named = words.filterNot { it in SEPARATORS }.let { w ->
            when {
                w.size >= 3 && TRIP_COUNT.matches(w.takeLast(2).joinToString(" ")) -> w.dropLast(2)
                w.size >= 3 && COUNT.matches(w.last()) && (RATING.matches(w[w.size - 2]) ||
                    (w.size >= 4 && RATING.matches(w.subList(w.size - 3, w.size - 1).joinToString(" ")))) -> w.dropLast(1)
                else -> w
            }
        }
        // The rating is the last word («4.9», «★4.9») or the last two («4.9 ★»), or the first («★ 4.9 أحمد محمد»); the
        // other words are the name, up to seven of them (a full Arabic name: «محمد بن عبدالله بن سعد آل فلان»). A whole number 1–5 after one to three words
        // is a rating too («أحمد 5»), unless a word is one the reader knows («يبعد 5») or a place word («شارع 5»): those
        // teach and name no one.
        val ratingAt = when {
            named.size in 2..8 && RATING.matches(named.last()) -> RatingAt.END_1
            named.size in 3..9 && RATING.matches(named.takeLast(2).joinToString(" ")) -> RatingAt.END_2
            named.size in 2..8 && RATING.matches(named.first()) && named.drop(1).all { w -> w.any { it.isLetter() } && w.none { it.isDigit() } } -> RatingAt.START_1
            named.size in 3..9 && RATING.matches(named.take(2).joinToString(" ")) && named.drop(2).all { w -> w.any { it.isLetter() } && w.none { it.isDigit() } } -> RatingAt.START_2
            named.size in 2..4 && WHOLE_RATING.matches(named.last()) && named.dropLast(1).none { w ->
                val l = w.lowercase()
                l in builtInWords || l in PLACE_WORDS || l in COUNTED_WORDS || w.any { it.isDigit() } || w.none { it.isLetter() }
            } -> RatingAt.END_1
            else -> null
        }
        val nameWords = when (ratingAt) {
            RatingAt.END_1 -> named.dropLast(1).toSet()
            RatingAt.END_2 -> named.dropLast(2).toSet()
            RatingAt.START_1 -> named.drop(1).toSet()
            RatingAt.START_2 -> named.drop(2).toSet()
            null -> emptySet()
        }
        val out = words.joinToString(" ") { w -> if (w in nameWords) shape(w) else w }
        val masked = if (out.count { it.isDigit() } >= MAX_DIGITS) out.map { if (it.isDigit()) '#' else it }.joinToString("") else out
        return masked.take(MAX_VERBATIM_TEXT).trim().ifEmpty { null }
    }

    /**
     * A rating alone on its line («4.9», «★4.95», «(4.8)») names the person on the line before it: the nearest text
     * before it within its parent's subtree, then its grandparent's (a row of the name and a row of star and rating),
     * else the line before it at the same depth. That short line is masked as [verbatim] masks a name before its rating.
     */
    private fun maskNamesBeforeRatings(nodes: MutableList<Node>) {
        fun under(j: Int, ancestor: Int): Boolean {
            var p = nodes[j].parent
            var hops = 0
            while (p >= 0 && hops++ < 64) { if (p == ancestor) return true; p = nodes[p].parent }
            return false
        }
        for (i in 1 until nodes.size) {
            if (nodes[i].text?.let(RATING::matches) != true) continue
            val parent = nodes[i].parent
            val grand = if (parent >= 0) nodes[parent].parent else -1
            val before = (i - 1 downTo 0).filter { nodes[it].text != null }
            val j = (if (parent >= 0) before.firstOrNull { under(it, parent) } else null)
                ?: (if (grand >= 0) before.firstOrNull { under(it, grand) } else null)
                ?: before.firstOrNull { nodes[it].depth == nodes[i].depth } ?: continue
            val name = nodes[j].text ?: continue
            if (name.split(' ').filterNot { it in SEPARATORS }.size <= 6 && name.none { it.isDigit() }) {
                val n = nodes[j]
                nodes[j] = Node(n.className, n.viewId, n.bounds, n.clickable, n.enabled, name.split(' ').joinToString(" ") { shape(it) }, n.depth, n.parent)
            }
        }
    }

    /** Arabic letters → «ا», Latin letters → «a»; digits and currency/punctuation marks stay. */
    fun shape(word: String): String = buildString {
        for (c in word) when {
            c.isDigit() -> append(c)
            c in '؀'..'ۿ' && c.isLetter() -> append('ا')
            c.isLetter() -> append('a')
            c in KEPT_MARKS -> append(c)
        }
    }

    /** 16 hex chars over the structure only (depth, class, view id, clickable): same layout, same signature. */
    fun signature(nodes: List<Node>): String {
        var h = -0x340d631b7bdddcdbL // FNV-1a 64 offset basis
        for (n in nodes) {
            // A plain text leaf (no id, not clickable) is the screen's content, not its layout: left out.
            if (!n.clickable && n.viewId.isEmpty() && n.text != null) continue
            for (c in "${n.depth}|${n.className}|${n.viewId}|${if (n.clickable) 1 else 0};") {
                h = h xor c.code.toLong()
                h *= 0x100000001b3L
            }
        }
        return h.toULong().toString(16).padStart(16, '0')
    }

    /**
     * The signature of a layout sent again because the driver accepted its offer by hand: distinct
     * from [signature], so the once-a-day rule (phone and server) does not drop it after the miss
     * sample of the same layout.
     */
    fun manualSignature(signature: String): String {
        var h = -0x340d631b7bdddcdbL
        for (c in "manual|$signature") {
            h = h xor c.code.toLong()
            h *= 0x100000001b3L
        }
        return h.toULong().toString(16).padStart(16, '0')
    }

    private enum class RatingAt { END_1, END_2, START_1, START_2 }
    private val SEPARATORS = setOf("-", "–", "—", "•", "·", "|", "/")
    /** A short link or a bare domain with a path: «wa.me/9665…», «t.me/x», «bit.ly/x», «example.com/x». */
    // Rx, not Regex: an inline «(?i)» is a syntax error in the remote engine's JavaScript, and «\\b» means another thing
    // there (audit M-1, 2026-11-24).
    private val LINK = Rx("${Rx.WORD_START}(?:[a-z0-9-]+\\.)+(?:me|ly|gl|com|net|org|io|co|sa|jo|link|app)(?:/\\S*)?${Rx.WORD_END}", true)
    /** Marks of a rider chat (Jeeny 24.1.0 names it in the description; ids elsewhere). */
    private val CHAT_MARKS = listOf("chat_screen_root", "chat_message", "message_text", "messages_list", "chat_input")
    /** Ids of a person's name the readers know: Petra's rider_name, Bolt's activeOrderClientName and riderInfoText. */
    private val PERSON_IDS = listOf("rider_name", "ridername", "activeorderclientname", "riderinfotext", "client_name", "clientname",
        "passenger_name", "passengername", "customer_name", "customername")
    private val WHITESPACE = Regex("\\s+")
    private const val BESIDE_NUMBER_WORDS = 3
    private val NUMBER = Regex("\\d{1,5}([.,٫]\\d{1,2})?")
    private val GLUED_TO_NUMBER = Regex("\\d{1,3}\\p{L}{2,12}")
    private val MONEY = Regex("\\d{1,5}[.,٫]\\d{2}")
    private val PLACE_WORDS = setOf("شارع", "طريق", "حي", "دوار", "جسر", "مخرج", "بناية", "عمارة", "street", "st", "road", "rd", "exit", "gate", "ave")
    private const val MAX_DIGITS = 7
    /** A rider's rating after the name: «4.9», «5.0», «4,8». */
    /** A whole-number rating after a name: «أحمد 5». */
    private val WHOLE_RATING = Regex("\\(?[1-5]\\)?")
    /** Words a small number follows that are no name: the pickup time mark and numbered places («بوابة 3»). */
    private val COUNTED_WORDS = setOf("يبعد", "يبعُد", "تبعد", "away", "بوابة", "بوابه", "صالة", "صاله", "طابق", "دور", "رقم",
        "مخرج", "gate", "terminal", "exit", "floor", "level", "no", "platform", "step", "خطوة", "stop", "محطة")
    /** The reader's own words, lowercase: never a name. */
    private val builtInWords: Set<String> by lazy { vocabulary() }
    private val RATING = Regex("\\(?[★☆⭐]?\\s?[1-5][.,٫][0-9]{1,2}\\s?[★☆⭐]?\\)?|[★☆⭐]\\s?[1-5]")
    /** A rider's trip count after the rating: «(120)», «(45 رحلة)», «(45 trips)». */
    private val COUNT = Regex("\\(\\d{1,5}\\)")
    private val TRIP_COUNT = Regex("\\(\\d{1,5}\\s(?:رحلة|رحلات|مشوار|مشاوير|trips?|rides?)\\)", RegexOption.IGNORE_CASE)
    private const val KEPT_MARKS = ".,:/%+-$€⃁﷼₡()"
}
