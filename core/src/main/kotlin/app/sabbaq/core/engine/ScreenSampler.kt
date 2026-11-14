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
    )

    class Sample(val nodes: List<Node>, val signature: String)

    /** Words the reader knows: the built-in vocabulary plus [extra] (shared lexicon), lowercase. */
    fun vocabulary(extra: Collection<String> = emptyList()): Set<String> =
        (JeenyLexicon.ACCEPT + JeenyLexicon.REJECT + JeenyLexicon.CURRENCY_SAR + JeenyLexicon.CURRENCY_JOD +
            JeenyLexicon.NOISE + JeenyLexicon.ONLINE + JeenyLexicon.UNIT_WORDS + JeenyLexicon.ACTIVE_RIDE +
            JeenyLexicon.CARD + JeenyLexicon.CASH + JeenyLexicon.TIME_WORDS + JeenyLexicon.RULE_WORDS + extra)
            .flatMap { it.lowercase().split(WHITESPACE) }
            .filter { it.isNotBlank() }
            .toSet()

    fun capture(root: UiNode, known: Set<String>, offerLabels: Boolean = false, besideNumber: Boolean = false, verbatim: Boolean = false): Sample {
        val nodes = ArrayList<Node>()
        val area = if (offerLabels) runCatching { root.bounds() }.getOrNull() else null
        val queue = ArrayDeque<Triple<UiNode, Int, Boolean>>()
        queue.addLast(Triple(root, 0, false))
        while (queue.isNotEmpty() && nodes.size < MAX_NODES) {
            val (node, depth, onButton) = queue.removeFirst()
            val raw = node.text?.takeIf { it.isNotBlank() } ?: node.description
            val b = runCatching { node.bounds() }.getOrNull()
            val button = area != null && b != null && isComposeButton(node, b, area)
            nodes += Node(
                className = node.className.orEmpty().substringAfterLast('.').filter { it.isLetterOrDigit() && it.code < 128 || it == '.' }.take(40),
                viewId = node.viewId.orEmpty().substringAfter(":id/").lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }.take(64),
                bounds = if (b == null) intArrayOf(0, 0, 0, 0) else intArrayOf(b.left, b.top, b.right, b.bottom),
                clickable = node.isClickable,
                enabled = node.isEnabled,
                text = if (verbatim) verbatim(raw) else redact(raw, (node.isClickable && isButtonClass(node.className)) || onButton || button, known, besideNumber),
                depth = depth,
            )
            for (i in 0 until node.childCount) {
                if (nodes.size + queue.size >= MAX_NODES) break
                node.child(i)?.let { queue.addLast(Triple(it, depth + 1, button)) }
            }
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
    fun redact(raw: String?, clickable: Boolean, known: Set<String>, besideNumber: Boolean = false): String? {
        val text = JeenyLexicon.latinDigits(raw.orEmpty()).replace(WHITESPACE, " ").trim()
        if (text.isEmpty()) return null
        val words = text.split(' ')
        val label = clickable && words.size <= BUTTON_LABEL_WORDS && text.length <= BUTTON_LABEL_MAX && text.none { it.isDigit() }
        val kept = if (besideNumber && text.length <= BUTTON_LABEL_MAX) wordBesideNumber(words, known) else -1
        val out = words.mapIndexedNotNull { index, word ->
            when {
                '@' in word || word.contains("http", ignoreCase = true) || word.startsWith("www.", ignoreCase = true) -> null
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
        val words = text.split(' ').filterNot { '@' in it || it.contains("http", ignoreCase = true) || it.startsWith("www.", ignoreCase = true) }
        // The rating is the last word («4.9», «★4.9») or the last two («4.9 ★»); the words before it are the name.
        val ratingWords = when {
            words.size in 2..4 && RATING.matches(words.last()) -> 1
            words.size in 3..5 && RATING.matches(words.takeLast(2).joinToString(" ")) -> 2
            else -> 0
        }
        val out = words.mapIndexed { i, w -> if (ratingWords > 0 && i < words.size - ratingWords) shape(w) else w }.joinToString(" ")
        val masked = if (out.count { it.isDigit() } >= MAX_DIGITS) out.map { if (it.isDigit()) '#' else it }.joinToString("") else out
        return masked.take(MAX_VERBATIM_TEXT).trim().ifEmpty { null }
    }

    /**
     * A rating alone on its line («4.9», «★4.95», «(4.8)») names the person on the line before it, at the same depth (its
     * sibling in breadth-first order): that short line is masked as [verbatim] masks a name written before its rating.
     */
    private fun maskNamesBeforeRatings(nodes: MutableList<Node>) {
        for (i in 1 until nodes.size) {
            if (nodes[i].text?.let(RATING::matches) != true) continue
            val j = (i - 1 downTo 0).firstOrNull { nodes[it].depth == nodes[i].depth && nodes[it].text != null } ?: continue
            val name = nodes[j].text ?: continue
            if (name.split(' ').size <= 3 && name.none { it.isDigit() }) {
                val n = nodes[j]
                nodes[j] = Node(n.className, n.viewId, n.bounds, n.clickable, n.enabled, name.split(' ').joinToString(" ") { shape(it) }, n.depth)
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
            for (c in "${n.depth}|${n.className}|${n.viewId}|${if (n.clickable) 1 else 0};") {
                h = h xor c.code.toLong()
                h *= 0x100000001b3L
            }
        }
        return java.lang.Long.toHexString(h).padStart(16, '0')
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
        return java.lang.Long.toHexString(h).padStart(16, '0')
    }

    private val WHITESPACE = Regex("\\s+")
    private const val BESIDE_NUMBER_WORDS = 3
    private val NUMBER = Regex("\\d{1,5}([.,٫]\\d{1,2})?")
    private val GLUED_TO_NUMBER = Regex("\\d{1,3}\\p{L}{2,12}")
    private val MONEY = Regex("\\d{1,5}[.,٫]\\d{2}")
    private val PLACE_WORDS = setOf("شارع", "طريق", "حي", "دوار", "جسر", "مخرج", "بناية", "عمارة", "street", "st", "road", "rd", "exit", "gate", "ave")
    private const val MAX_DIGITS = 7
    /** A rider's rating after the name: «4.9», «5.0», «4,8». */
    private val RATING = Regex("\\(?[★⭐]?\\s?[1-5][.,٫][0-9]{1,2}\\s?[★⭐]?\\)?|[★⭐]\\s?[1-5]")
    private const val KEPT_MARKS = ".,:/%+-$€⃁﷼₡()"
}
