package app.sabbaq.core.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * How a tap is aimed and sent (schema 5, docs/REMOTE_ENGINE_V5.md): how many parents above its direct one the accept
 * label may climb to reach a clickable control, how tall that control may be before it is taken for a whole card
 * (Jeeny 24.1.0's clickable offer card, 2026-11-08), and the order of the tap methods. The defaults are the engine's own.
 */
data class TapRules(
    val climbHops: Int = 3,
    val maxTargetShare: Double = 0.25,
    /** "semantic" the node's own click, "parent" its parent's click, "gesture" a touch at its centre. */
    val methods: List<String> = DEFAULT_METHODS,
    /** How a rooted phone writes its touch (schema 14, RootTap.WRITES); the reference's sendevent lines by default. */
    val rootWrite: String = RootTap.WRITE_SENDEVENT,
    /**
     * Which code runs the accept cycle when no remote package does (schema 14, audit 10 UPG-13): "phone" the host's own
     * cycle, "machine" the cycle machine the remote package runs (AcceptHost), on the phone, so both paths are one code.
     */
    val cycle: String = CYCLE_PHONE,
) {
    companion object {
        const val CYCLE_PHONE = "phone"
        const val CYCLE_MACHINE = "machine"
        val CYCLES = listOf(CYCLE_PHONE, CYCLE_MACHINE)
        val DEFAULT_METHODS = listOf("semantic", "parent", "gesture")
        // «swipe» and «swipe_reverse» slide across the control (SwipePlan, audit 32-02); never in the default order.
        val METHODS = setOf("semantic", "parent", "gesture", "swipe", "swipe_reverse")
        val CLIMB = 0..6
        val SHARE = 0.05..1.0
    }
}

/**
 * A screen profile: one ride-app screen described as data, so a changed screen is read and tapped right without an
 * app update (schema 5). Selectors and named extractors only — never a pattern from the server, which could freeze
 * the reader. What a profile does not name is read by the built-in reader, so a profile can only add to it.
 */
data class ScreenProfile(
    val id: String,
    val app: RideApp,
    val from: List<Int>? = null,
    val to: List<Int>? = null,
    val mode: Mode = Mode.SHADOW,
    val kind: Kind = Kind.OFFER,
    val whenAll: List<Selector> = emptyList(),
    val unless: List<Selector> = emptyList(),
    val accept: AcceptRule? = null,
    val price: FieldRule? = null,
    val minutes: FieldRule? = null,
    val destination: FieldRule? = null,
    val pickup: FieldRule? = null,
    val confirm: List<Selector> = emptyList(),
    val stillOffer: List<Selector> = emptyList(),
    /** What the drivers' conditions read besides fare, minutes and destination: every address, payment, rating. */
    val addresses: FieldRule? = null,
    val cash: List<Selector> = emptyList(),
    val card: List<Selector> = emptyList(),
    val rating: FieldRule? = null,
    val waitSave: List<Selector> = emptyList(),
    /** Taps after the accept tap, in order: a second confirm dialog a ride app may add (up to 3 steps). */
    val afterAccept: List<Step> = emptyList(),
    /** Schema 16 (Gemini 279 #103): the bonus beside the earnings, added to [price] as the built-in reader adds its own. */
    val bonus: FieldRule? = null,
) {
    /** One follow-up tap: the first control matching [find] within [withinMs] of the previous tap. */
    data class Step(val find: List<Selector>, val withinMs: Long = 1500L)

    enum class Mode { SHADOW, LIVE, BLOCK }
    enum class Kind { OFFER, TRIP, NOT_OFFER }

    /**
     * Every condition must hold. Texts compare without case and with Latin digits; [region] is a fraction of the
     * screen's height; [inAccept] matches the accept control's own text (a fare written inside the button).
     */
    data class Selector(
        val id: String? = null, val text: String? = null, val starts: String? = null, val contains: String? = null,
        val cls: String? = null, val clickable: Boolean? = null, val region: Pair<Double, Double>? = null, val inAccept: Boolean = false,
        /** Schema 16 (Gemini 279 #103): these words as whole words in the text, never inside another word («sar» in «Ansar»). */
        val word: String? = null,
    )

    data class AcceptRule(val find: List<Selector>, val climb: Int? = null, val maxShare: Double? = null, val point: Point = Point.TARGET)

    /** Where the tap lands: the chosen control's centre, the label's own centre, or a fixed fraction of the label's box. */
    enum class Point { TARGET, LABEL }

    /** [exclude] (schema 13, audit 08 UPG-07): a node that matches any of them is never this field, wherever [find] points. */
    data class FieldRule(val find: List<Selector>, val take: Take = Take.NUMBER, val range: ClosedFloatingPointRange<Double>? = null, val last: Boolean = false,
                         val exclude: List<Selector> = emptyList())

    enum class Take { NUMBER, CURRENCY_NUMBER, TEXT }

    fun covers(version: List<Int>?): Boolean {
        if (from == null && to == null) return true
        val v = version ?: return false
        return (from == null || compare(v, from) >= 0) && (to == null || compare(v, to) <= 0)
    }

    companion object {
        const val MAX_PROFILES = 20
        const val MAX_SELECTORS = 8
        const val MAX_TEXT = 40
        const val MAX_NODES = 2000
        const val MAX_STEPS = 3
        val STEP_WITHIN = 100L..5000L
        private val ID = Regex("^[a-z0-9_]{1,32}$")
        private val VIEW_ID = Regex("^[A-Za-z0-9_]{1,64}$")
        private val CLS = Regex("^[A-Za-z0-9_.]{1,64}$")
        private val VERSION = Regex("^[0-9]{1,4}(\\.[0-9]{1,5}){0,3}$")
        val KEYS = setOf("id", "app", "versions", "mode", "kind", "when", "unless", "accept", "price", "minutes", "destination", "pickup", "confirm", "still_offer",
            "addresses", "payment", "rating", "wait_save", "after_accept", "bonus")
        private val SELECTOR_KEYS = setOf("id", "text", "starts", "contains", "cls", "clickable", "region", "in", "word")

        fun version(raw: String?): List<Int>? = raw?.trim()?.takeIf { VERSION.matches(it) }?.split('.')?.map { it.toInt() }

        fun compare(a: List<Int>, b: List<Int>): Int {
            for (i in 0 until maxOf(a.size, b.size)) {
                val d = (a.getOrElse(i) { 0 }).compareTo(b.getOrElse(i) { 0 })
                if (d != 0) return d
            }
            return 0
        }

        /** The profiles in [el], or the reasons they are refused; one bad field refuses the whole policy. */
        fun parseAll(el: JsonElement?, errors: MutableList<String>): List<ScreenProfile> {
            val arr = el as? JsonArray ?: run { errors += "profiles"; return emptyList() }
            if (arr.size > MAX_PROFILES) { errors += "profiles:too_many"; return emptyList() }
            val out = ArrayList<ScreenProfile>()
            val ids = HashSet<String>()
            arr.forEachIndexed { i, item -> parse(item, "profiles[$i]", errors)?.let { p -> if (!ids.add(p.id)) errors += "profiles[$i]:duplicate_id" else out += p } }
            return out
        }

        private fun parse(el: JsonElement, at: String, errors: MutableList<String>): ScreenProfile? {
            val o = el as? JsonObject ?: run { errors += at; return null }
            val before = errors.size
            for (k in o.keys) if (k !in KEYS) errors += "$at:unknown:$k"
            val id = str(o["id"])?.takeIf { ID.matches(it) } ?: run { errors += "$at:id"; "" }
            val app = when (str(o["app"])) { "jeeny" -> RideApp.JEENY; "bolt" -> RideApp.BOLT; "petra" -> RideApp.PETRA; else -> { errors += "$at:app"; RideApp.JEENY } }
            var from: List<Int>? = null; var to: List<Int>? = null
            o["versions"]?.let { v ->
                val vo = v as? JsonObject
                if (vo == null || vo.keys.any { it !in setOf("from", "to") }) { errors += "$at:versions"; return@let }
                vo["from"]?.let { from = version(str(it)) ?: run { errors += "$at:versions"; null } }
                vo["to"]?.let { to = version(str(it)) ?: run { errors += "$at:versions"; null } }
            }
            val mode = when (str(o["mode"]) ?: "shadow") { "shadow" -> Mode.SHADOW; "live" -> Mode.LIVE; "block" -> Mode.BLOCK; else -> { errors += "$at:mode"; Mode.SHADOW } }
            val kind = when (str(o["kind"]) ?: "offer") { "offer" -> Kind.OFFER; "trip" -> Kind.TRIP; "not_offer" -> Kind.NOT_OFFER; else -> { errors += "$at:kind"; Kind.OFFER } }
            val whenAll = selectors(o["when"], "$at:when", errors, required = true)
            val unless = selectors(o["unless"], "$at:unless", errors)
            val accept = o["accept"]?.let { a ->
                val ao = a as? JsonObject ?: run { errors += "$at:accept"; return@let null }
                for (k in ao.keys) if (k !in setOf("find", "climb", "max_share", "point")) errors += "$at:accept:unknown:$k"
                val climb = ao["climb"]?.let { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.contentOrNull?.toIntOrNull()?.takeIf { n -> n in TapRules.CLIMB } ?: run { errors += "$at:accept:climb"; null } }
                val share = ao["max_share"]?.let { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.doubleOrNull?.takeIf { d -> d in TapRules.SHARE } ?: run { errors += "$at:accept:max_share"; null } }
                val point = when (str(ao["point"]) ?: "target") { "target" -> Point.TARGET; "label" -> Point.LABEL; else -> { errors += "$at:accept:point"; Point.TARGET } }
                AcceptRule(selectors(ao["find"], "$at:accept:find", errors, required = true), climb, share, point)
            }
            if (kind == Kind.OFFER && mode != Mode.BLOCK && accept == null) errors += "$at:accept_required"
            val price = field(o["price"], "$at:price", errors)
            val minutes = field(o["minutes"], "$at:minutes", errors)
            val destination = field(o["destination"], "$at:destination", errors)
            val pickup = field(o["pickup"], "$at:pickup", errors)
            val confirm = selectors(o["confirm"], "$at:confirm", errors)
            val stillOffer = selectors(o["still_offer"], "$at:still_offer", errors)
            val addresses = field(o["addresses"], "$at:addresses", errors)
            val rating = field(o["rating"], "$at:rating", errors)
            val bonus = field(o["bonus"], "$at:bonus", errors)
            val waitSave = selectors(o["wait_save"], "$at:wait_save", errors)
            var cash = emptyList<Selector>(); var card = emptyList<Selector>()
            o["payment"]?.let { pay ->
                val po = pay as? JsonObject
                if (po == null || po.isEmpty() || po.keys.any { it !in setOf("cash", "card") }) { errors += "$at:payment"; return@let }
                cash = selectors(po["cash"], "$at:payment:cash", errors); card = selectors(po["card"], "$at:payment:card", errors)
            }
            val steps = ArrayList<Step>()
            o["after_accept"]?.let { a ->
                val arr = a as? JsonArray
                if (arr == null || arr.isEmpty() || arr.size > MAX_STEPS) { errors += "$at:after_accept"; return@let }
                arr.forEachIndexed { i, item ->
                    val so = item as? JsonObject
                    if (so == null || so.keys.any { it !in setOf("find", "within_ms") }) { errors += "$at:after_accept[$i]"; return@forEachIndexed }
                    val within = so["within_ms"]?.let { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.contentOrNull?.toLongOrNull()?.takeIf { n -> n in STEP_WITHIN }
                        ?: run { errors += "$at:after_accept[$i]:within_ms"; null } } ?: 1500L
                    steps += Step(selectors(so["find"], "$at:after_accept[$i]:find", errors, required = true), within)
                }
            }
            if (errors.size > before) return null
            return ScreenProfile(id, app, from, to, mode, kind, whenAll, unless, accept, price, minutes, destination, pickup, confirm, stillOffer,
                addresses, cash, card, rating, waitSave, steps, bonus = bonus)
        }

        private fun field(el: JsonElement?, at: String, errors: MutableList<String>): FieldRule? {
            el ?: return null
            val o = el as? JsonObject ?: run { errors += at; return null }
            for (k in o.keys) if (k !in setOf("find", "take", "range", "pick", "exclude")) errors += "$at:unknown:$k"
            val take = when (str(o["take"]) ?: "number") { "number" -> Take.NUMBER; "currency_number" -> Take.CURRENCY_NUMBER; "text" -> Take.TEXT; else -> { errors += "$at:take"; Take.NUMBER } }
            val range = o["range"]?.let { r ->
                val a = (r as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.doubleOrNull }
                if (a == null || a.size != 2 || a.any { it == null } || a[0]!! > a[1]!! || a[0]!! < 0.0 || a[1]!! > 100_000.0) { errors += "$at:range"; null } else a[0]!!..a[1]!!
            }
            val last = when (str(o["pick"]) ?: "first") { "first" -> false; "last" -> true; else -> { errors += "$at:pick"; false } }
            return FieldRule(selectors(o["find"], "$at:find", errors, required = true), take, range, last,
                selectors(o["exclude"], "$at:exclude", errors))
        }

        private fun selectors(el: JsonElement?, at: String, errors: MutableList<String>, required: Boolean = false): List<Selector> {
            if (el == null) { if (required) errors += at; return emptyList() }
            val arr = el as? JsonArray ?: run { errors += at; return emptyList() }
            if (arr.size > MAX_SELECTORS || (required && arr.isEmpty())) { errors += at; return emptyList() }
            return arr.mapIndexedNotNull { i, item ->
                val o = item as? JsonObject ?: run { errors += "$at[$i]"; return@mapIndexedNotNull null }
                if (o.isEmpty() || o.keys.any { it !in SELECTOR_KEYS }) { errors += "$at[$i]"; return@mapIndexedNotNull null }
                fun text(k: String): String? = o[k]?.let { v -> str(v)?.trim()?.takeIf { s -> s.length in 1..MAX_TEXT && s.none(Char::isISOControl) } ?: run { errors += "$at[$i]:$k"; null } }
                val id = o["id"]?.let { str(it)?.takeIf(VIEW_ID::matches) ?: run { errors += "$at[$i]:id"; null } }
                val cls = o["cls"]?.let { str(it)?.takeIf(CLS::matches) ?: run { errors += "$at[$i]:cls"; null } }
                val clickable = o["clickable"]?.let { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.booleanOrNull ?: run { errors += "$at[$i]:clickable"; null } }
                val region = o["region"]?.let { r ->
                    val a = (r as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.doubleOrNull }
                    if (a == null || a.size != 2 || a.any { it == null || it < 0.0 || it > 1.0 } || a[0]!! >= a[1]!!) { errors += "$at[$i]:region"; null } else a[0]!! to a[1]!!
                }
                val inAccept = o["in"]?.let { if (str(it) == "accept") true else { errors += "$at[$i]:in"; false } } ?: false
                Selector(id, text("text"), text("starts"), text("contains"), cls, clickable, region, inAccept, word = text("word"))
            }
        }

        private fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}

/** What a profile read from one screen. Null fields were not named by the profile, or not found. */
data class ProfileRead(
    val profile: ScreenProfile,
    val accept: UiNode? = null,
    val clickX: Int = 0, val clickY: Int = 0,
    val price: Double? = null,
    val minutes: Int? = null,
    val destination: String? = null,
    val pickup: String? = null,
    val addresses: List<String>? = null,
    val payment: Payment? = null,
    /** A cash or card selector of the profile matched (ParsedRide.paymentSeen). */
    val paymentSeen: Boolean = false,
    val rating: Double? = null,
    /** The profile's own bonus (schema 16), added to [price] by RideApps. */
    val bonus: Double? = null,
    val waitSave: Boolean? = null,
)

/**
 * Reads a screen with the policy's profiles (docs/REMOTE_ENGINE_V5.md). Bounded to [ScreenProfile.MAX_NODES] nodes
 * and never throws: any failure is no profile, and the built-in reader decides alone.
 */
object ScreenProfiles {
    /** [mark]: the text is an element's name taken from its description («ride_offer_card_earnings»). */
    private class Seen(val node: UiNode, val text: String, val bounds: app.sabbaq.core.Bounds, val mark: Boolean = false) {
        /** [text] as one form for comparing (ArabicNormalizer.unify), made once per node. */
        val key: String by lazy { ArabicNormalizer.unify(text) }
    }

    private val ELEMENT_NAME = Regex("^[a-z]+(_[a-z0-9]+)+$")

    /** The first profile for [app] at [version] whose screen markers all match, read; null when none applies or the walk was cut. */
    fun read(
        profiles: List<ScreenProfile>, app: RideApp, version: String?, root: UiNode, screenHeight: Int, currency: Rx, tap: TapRules,
        deadline: Long = 0L,
        uptimeMs: () -> Long = { 0L },
        abort: app.sabbaq.core.AbortFlag? = null,
        maxNodes: Int = ScreenProfile.MAX_NODES,
    ): ProfileRead? = (resolve(profiles, app, version, root, screenHeight, currency, tap, deadline, uptimeMs, abort, maxNodes) as? Outcome.Applied)?.read

    /**
     * What the profiles made of one screen. [Outcome.Cut] is a walk that did not finish (the read's deadline, a newer
     * frame's abort, or an error): no profile could be judged, which is not the same as none applying, because a block
     * profile may be the one that was not reached.
     */
    sealed interface Outcome {
        data class Applied(val read: ProfileRead) : Outcome
        data object None : Outcome
        /** [reason] is "deadline", "abort" or "error". */
        data class Cut(val reason: String) : Outcome
    }

    /** As [read], telling a walk that was cut apart from no profile applying. */
    fun resolve(
        profiles: List<ScreenProfile>, app: RideApp, version: String?, root: UiNode, screenHeight: Int, currency: Rx, tap: TapRules,
        /** Uptime ms after which the walk gives up (0 = none): the read's own deadline, which a profile may not outlast. */
        deadline: Long = 0L,
        uptimeMs: () -> Long = { 0L },
        abort: app.sabbaq.core.AbortFlag? = null,
        maxNodes: Int = ScreenProfile.MAX_NODES,
    ): Outcome = runCatching {
        val mine = profiles.filter { it.app == app }
        if (mine.isEmpty()) return Outcome.None
        val v = ScreenProfile.version(version)
        var cut = ""
        val nodes = flatten(root, maxNodes.coerceIn(1, ScreenProfile.MAX_NODES)) {
            cut = when {
                abort?.get() == true -> "abort"
                deadline != 0L && uptimeMs() > deadline -> "deadline"
                else -> ""
            }
            cut.isNotEmpty()
        } ?: return Outcome.Cut(cut.ifEmpty { "deadline" })
        val height = screenHeight.coerceAtLeast(1)
        for (p in mine) {
            if (!p.covers(v)) continue
            if (!p.whenAll.all { s -> nodes.any { matches(it, s, height, null) } }) continue
            if (p.unless.any { s -> nodes.any { matches(it, s, height, null) } }) continue
            return Outcome.Applied(readWith(p, nodes, height, currency, tap))
        }
        Outcome.None
    }.getOrElse { Outcome.Cut("error") }

    /**
     * True when a live profile's [ScreenProfile.confirm] markers are all on screen after a tap, false for its
     * [ScreenProfile.stillOffer] markers, null when no profile says. A null [app] or [version] (unknown where the tap is
     * checked) does not exclude a profile: its markers are specific enough to stand alone. The walk is bounded like a
     * read's ([JeenyScreenReader.nodeCap]).
     */
    fun confirmState(profiles: List<ScreenProfile>, app: RideApp?, version: String?, root: UiNode, screenHeight: Int): Boolean? = runCatching {
        val live = profiles.filter { it.mode == ScreenProfile.Mode.LIVE && (it.confirm.isNotEmpty() || it.stillOffer.isNotEmpty()) }
        if (live.isEmpty()) return null
        val v = ScreenProfile.version(version)
        val height = screenHeight.coerceAtLeast(1)
        val nodes = flatten(root, JeenyScreenReader.nodeCap(height)) ?: return null
        for (p in live) {
            if ((app != null && p.app != app) || (v != null && !p.covers(v))) continue
            if (p.confirm.isNotEmpty() && p.confirm.all { s -> nodes.any { matches(it, s, height, null) } }) return true
            if (p.stillOffer.isNotEmpty() && p.stillOffer.all { s -> nodes.any { matches(it, s, height, null) } }) return false
        }
        null
    }.getOrNull()

    private fun readWith(p: ScreenProfile, nodes: List<Seen>, height: Int, currency: Rx, tap: TapRules): ProfileRead {
        val acceptRule = p.accept
        var accept: UiNode? = null; var label: Seen? = null
        if (acceptRule != null) {
            // A disabled control is no accept target (audit A1-14).
            label = acceptRule.find.firstNotNullOfOrNull { s ->
                nodes.firstOrNull { matches(it, s, height, null) && runCatching { it.node.isEnabled }.getOrDefault(true) }
            }
            if (label != null) accept = target(label.node, acceptRule.climb ?: tap.climbHops, acceptRule.maxShare ?: tap.maxTargetShare, height)
                // The control climbed to is disabled too (a Compose button disabled around an enabled label; audit M-12).
                .takeIf { t -> runCatching { t.isEnabled }.getOrDefault(true) }
        }
        // The accept label itself, by identity (audit 01 H-6): another node with the same words is not it.
        val acceptSeen = label
        val point = if (acceptRule?.point == ScreenProfile.Point.LABEL || accept === label?.node) label?.bounds else accept?.let { runCatching { it.bounds() }.getOrNull() }
        // Payment is read from words only, never from an element's name (audit 08 UPG-07).
        val words = if (p.cash.isEmpty() && p.card.isEmpty()) nodes else nodes.filter { !it.mark }
        return ProfileRead(
            p, accept, point?.centerX ?: 0, point?.centerY ?: 0,
            price = p.price?.let { number(it, nodes, height, acceptSeen, currency) },
            minutes = p.minutes?.let { number(it, nodes, height, acceptSeen, currency)?.toInt() },
            destination = p.destination?.let { text(it, nodes, height, acceptSeen) },
            pickup = p.pickup?.let { text(it, nodes, height, acceptSeen) },
            addresses = p.addresses?.let { rule -> rule.find.flatMap { s -> nodes.filter { matches(it, s, height, acceptSeen) && it.text.isNotBlank() && !excluded(rule, it, height, acceptSeen) } }
                .mapNotNull { runCatching { it.node.text ?: it.node.description }.getOrNull()?.trim()?.take(120) }.distinct().take(6) },
            paymentSeen = (p.cash.isNotEmpty() && p.cash.all { s -> words.any { matches(it, s, height, acceptSeen) } }) ||
                (p.card.isNotEmpty() && p.card.all { s -> words.any { matches(it, s, height, acceptSeen) } }),
            payment = run {
                val cash = p.cash.isNotEmpty() && p.cash.all { s -> words.any { matches(it, s, height, acceptSeen) } }
                val card = p.card.isNotEmpty() && p.card.all { s -> words.any { matches(it, s, height, acceptSeen) } }
                // Both on one card is a payment not known, as the built-in readers say (audit A1-14; rule 1.5).
                when {
                    cash && card -> Payment.UNKNOWN
                    cash -> Payment.CASH
                    card -> Payment.CARD
                    p.cash.isNotEmpty() || p.card.isNotEmpty() -> Payment.UNKNOWN
                    else -> null
                }
            },
            rating = p.rating?.let { number(it, nodes, height, acceptSeen, currency) },
            bonus = p.bonus?.let { number(it, nodes, height, acceptSeen, currency) },
            waitSave = if (p.waitSave.isEmpty()) null else p.waitSave.all { s -> nodes.any { matches(it, s, height, acceptSeen) } },
        )
    }

    /**
     * The control the [step] of a live profile's [ScreenProfile.afterAccept] names on [root], ready to tap (its
     * clickable parent within the tap rules), or null while it has not appeared.
     */
    fun followUp(step: ScreenProfile.Step, root: UiNode, screenHeight: Int, tap: TapRules): UiNode? = runCatching {
        val height = screenHeight.coerceAtLeast(1)
        // Bounded like a read and confirmState: the reader's node cap for this screen, not the interpreter's 2000.
        val nodes = flatten(root, JeenyScreenReader.nodeCap(height)) ?: return null
        val found = step.find.firstNotNullOfOrNull { s ->
            nodes.firstOrNull { matches(it, s, height, null) && runCatching { it.node.isEnabled }.getOrDefault(true) }
        } ?: return null
        target(found.node, tap.climbHops, tap.maxTargetShare, height).takeIf { t -> runCatching { t.isEnabled }.getOrDefault(true) }
    }.getOrNull()

    /**
     * The control to tap for [label]: itself when clickable, else its nearest clickable parent, the direct one or up to
     * [climb] parents above it, unless that parent is taller than [share] of the screen (a whole card).
     */
    fun target(label: UiNode, climb: Int, share: Double, height: Int): UiNode {
        if (label.isClickable) return label
        var a = runCatching { label.parent() }.getOrNull(); var hops = 0
        while (a != null && !a.isClickable && hops < climb) { a = runCatching { a!!.parent() }.getOrNull(); hops++ }
        if (a != null && a.isClickable && hops < climb + 1) {
            val b = runCatching { a.bounds() }.getOrNull()
            if (b != null && (b.bottom - b.top) <= height * share) return a
        }
        return label
    }

    /** Whether the tap ladder may click [parent] of the tapped node: never a control taller than [share] of the screen. */
    fun parentAllowed(parent: UiNode?, share: Double, height: Int): Boolean {
        val b = parent?.let { runCatching { it.bounds() }.getOrNull() } ?: return false
        return (b.bottom - b.top) <= height.coerceAtLeast(1) * share
    }

    private fun number(rule: ScreenProfile.FieldRule, nodes: List<Seen>, height: Int, acceptSeen: Seen?, currency: Rx): Double? {
        for (s in rule.find) {
            // «in»: "accept" with other conditions passes them all (audit H-6: the accept label was taken whatever they
            // said, so a profile's «contains: ر.س» read the minutes in «قبول 5 دقائق»); alone, it is the label itself.
            val alone = s.inAccept && s.id == null && s.text == null && s.starts == null && s.contains == null &&
                s.cls == null && s.clickable == null && s.region == null
            // Alone, the label is still held to the rule's exclusions (audit 01 H-6).
            val texts = if (alone) listOfNotNull(acceptSeen?.takeIf { !excluded(rule, it, height, acceptSeen) }?.text) else nodes.filter { matches(it, s, height, acceptSeen) && !excluded(rule, it, height, acceptSeen) }.map { it.text }
            val ordered = if (rule.last) texts.reversed() else texts
            for (t in ordered) {
                val value = when (rule.take) {
                    // The currency as a word, by the built-in reader's own pattern: «sar» inside «Al Ansar St 12» is no fare.
                    // The number next to the currency mark first: in «قبول 5 دقائق | 25.50 ر.س» the first number is the minutes (A1-14).
                    ScreenProfile.Take.CURRENCY_NUMBER -> if (currency.found(t)) JeenyLexicon.priceAmount(t) ?: JeenyLexicon.amount(JeenyLexicon.firstNumber(t)) else null
                    ScreenProfile.Take.NUMBER -> JeenyLexicon.amount(JeenyLexicon.firstNumber(t))
                    ScreenProfile.Take.TEXT -> null
                }
                if (value != null && (rule.range == null || value in rule.range)) return value
            }
        }
        return null
    }

    private fun excluded(rule: ScreenProfile.FieldRule, n: Seen, height: Int, acceptSeen: Seen?): Boolean =
        rule.exclude.any { matches(n, it, height, acceptSeen) }

    private fun text(rule: ScreenProfile.FieldRule, nodes: List<Seen>, height: Int, acceptSeen: Seen?): String? {
        for (s in rule.find) {
            val found = nodes.filter { matches(it, s, height, acceptSeen) && it.text.isNotBlank() && !excluded(rule, it, height, acceptSeen) }
            val pick = if (rule.last) found.lastOrNull() else found.firstOrNull()
            if (pick != null) return runCatching { pick.node.text ?: pick.node.description }.getOrNull()?.trim()?.take(120)
        }
        return null
    }

    /**
     * A text as profiles compare it: Latin digits, no direction marks, lower case, and every run of whitespace one space.
     * Field samples arrive with their whitespace folded, so a profile written from them must match the live screen too:
     * Jeeny's «يبعُد {الدقائق} دقائق» with an empty value keeps two spaces, and v3/v4's exact «يبعُد دقائق» never matched
     * on a phone (2026-11-19, no profile report in 7 days).
     */
    internal fun fold(raw: String): String {
        val s = JeenyLexicon.latinDigits(raw.trim()).lowercase()
        if (s.none { it.isWhitespace() || silent(it) }) return s
        val out = StringBuilder(s.length)
        var space = false
        for (c in s) {
            if (silent(c)) continue
            if (c.isWhitespace()) { if (!space) out.append(' '); space = true } else { out.append(c); space = false }
        }
        return out.toString()
    }

    /** [w] in [text] with no letter or digit right before or after it. */
    internal fun wholeWord(text: String, w: String): Boolean {
        if (w.isEmpty()) return false
        var from = 0
        while (true) {
            val i = text.indexOf(w, from)
            if (i < 0) return false
            val before = if (i == 0) ' ' else text[i - 1]
            val after = if (i + w.length >= text.length) ' ' else text[i + w.length]
            if (!before.isLetterOrDigit() && !after.isLetterOrDigit()) return true
            from = i + 1
        }
    }

    /** Harakat and tatweel, folded on both sides: Jeeny writes «يبعُد», a profile «يبعد» (audit 08 UPG-06). */
    private fun silent(c: Char): Boolean = c in '\u064B'..'\u065F' || c == '\u0670' || c == '\u0640'

    private fun matches(n: Seen, s: ScreenProfile.Selector, height: Int, acceptSeen: Seen?): Boolean {
        // «in»: "accept" is one more condition with the others, not instead of them (audit A1-14).
        if (s.inAccept && (acceptSeen == null || n !== acceptSeen)) return false
        if (s.id != null && runCatching { n.node.viewId }.getOrNull()?.substringAfter(":id/") != s.id) return false
        // Compared as one form (Gemini 279 #102): «إلغاء» in a profile meets «الغاء» on the screen, and «ﻻ» meets «لا».
        if (s.text != null && n.key != ArabicNormalizer.unify(fold(s.text))) return false
        if (s.starts != null && !n.key.startsWith(ArabicNormalizer.unify(fold(s.starts)))) return false
        if (s.contains != null && !n.key.contains(ArabicNormalizer.unify(fold(s.contains)))) return false
        if (s.word != null && !wholeWord(n.key, ArabicNormalizer.unify(fold(s.word)))) return false
        if (s.cls != null && runCatching { n.node.className }.getOrNull()?.endsWith(s.cls) != true) return false
        if (s.clickable != null && runCatching { n.node.isClickable }.getOrDefault(false) != s.clickable) return false
        if (s.region != null) {
            val mid = (n.bounds.top + n.bounds.bottom) / 2.0 / height
            if (mid < s.region.first || mid > s.region.second) return false
        }
        return true
    }

    /** The nodes under [root], breadth first, at most [cap]; null when [stop] says the read's time ran out. */
    private fun flatten(root: UiNode, cap: Int = ScreenProfile.MAX_NODES, stop: (() -> Boolean)? = null): List<Seen>? {
        val out = ArrayList<Seen>()
        val queue = ArrayDeque<UiNode>().apply { addLast(root) }
        while (queue.isNotEmpty() && out.size < cap) {
            if (stop != null && (out.size and 7) == 0 && stop()) return null
            val n = queue.removeFirst()
            val text = runCatching { n.text }.getOrNull()
            val raw = runCatching { text?.takeIf { it.isNotBlank() } ?: n.description }.getOrNull().orEmpty()
            val b = runCatching { n.bounds() }.getOrNull() ?: app.sabbaq.core.Bounds(0, 0, 0, 0)
            out += Seen(n, fold(raw), b, mark = text.isNullOrBlank() && ELEMENT_NAME.matches(raw.trim()))
            val count = runCatching { n.childCount }.getOrDefault(0)
            // The queue holds no more than the walk can take: a wide tree no longer queues thousands it never visits.
            for (i in 0 until count) {
                if (out.size + queue.size >= cap) break
                runCatching { n.child(i) }.getOrNull()?.let(queue::addLast)
            }
        }
        return out
    }
}
