package app.sabbaq.core.engine

/**
 * Bolt's and Petra's offer read by the ride app's own view ids (Gemini 279 #39): a few lookups the ride app answers in
 * its own process instead of a walk of the screen. The ids are the policy's lists (`bolt.*_ids`, `petra.*_ids`), so a
 * renamed view is fixed from the field. Off until field samples prove it (switch `direct_id_path`, schema 17); meanwhile
 * the phone reads each Bolt or Petra offer this way too, after the walk and off the read's thread, and reports whether
 * the two agree (DEVICE_INFO `dip.*`, [compare]).
 *
 * It decides alone only for conditions that need nothing but the fare and the pickup minutes; anything else (a
 * destination, payment, rating, distance, profit, a trip screen's id) goes to the walk as before.
 */
object DirectIdRead {
    class Ids(val accept: List<String>, val price: List<String>, val time: List<String>, val stop: List<String>)

    fun idsOf(app: RideApp, policy: EnginePolicy): Ids? = when (app) {
        // Bolt's generic «button» id is an accept control only with its word (the walk's rule): never by its id alone.
        RideApp.BOLT -> Ids(policy.list("bolt.accept_ids").filter { it != BoltScreenReader.GENERIC_ID }, policy.list("bolt.price_ids"),
            emptyList(), policy.list("bolt.active_ids"))
        RideApp.PETRA -> Ids(policy.list("petra.accept_ids"), policy.list("petra.price_ids"), policy.list("petra.time_ids"),
            policy.list("petra.trip_ids") + policy.list("petra.cancel_ids"))
        else -> null
    }

    /** The driver's conditions need nothing the ids do not give: no destination, payment, rating, distance or profit rule. */
    fun usable(config: EngineConfig, nowMs: Long): Boolean = !config.needsFullTree && !config.pickupKmOn && !config.profitOn &&
        !(config.ratingFilterEnabled && config.minRating > 0.0) && config.waitSaveFilterMode != WaitSaveMode.EXCLUDE &&
        config.highYieldRescueHourly <= 0.0 && config.snipingNoDest && AvoidanceBands.active(config.avoidBands, nowMs).isEmpty()

    /** The id path decides this frame: switched on, Bolt or Petra, no screen profile of that app, and conditions it can read. */
    fun on(app: RideApp, config: EngineConfig, nowMs: Long): Boolean = config.policy.switches.directIdPath &&
        (app == RideApp.BOLT || app == RideApp.PETRA) && config.policy.profiles.none { it.app == app } && usable(config, nowMs)

    /**
     * The offer by ids on [root] (the live window of [packageName]), or null for the walk to read it. [decide] false reads
     * what the ids give whatever the conditions (the field comparison).
     */
    fun read(app: RideApp, root: UiNode, packageName: String, screenHeight: Int, config: EngineConfig, decide: Boolean = true): ParsedRide? {
        val ids = idsOf(app, config.policy) ?: return null
        fun find(id: String): List<UiNode> =
            runCatching { root.findByViewId(if (':' in id) id else "$packageName:id/$id") }.getOrDefault(emptyList())
        // A trip screen's id anywhere: the walk decides (it knows trip screens by words as well).
        if (ids.stop.any { find(it).isNotEmpty() }) return null
        val accept = ids.accept.firstNotNullOfOrNull { id ->
            find(id).firstOrNull { n ->
                runCatching { n.isEnabled }.getOrDefault(true) &&
                    runCatching { n.bounds() }.getOrNull()?.let { it.right > it.left && it.bottom > it.top } == true
            }
        } ?: return null
        val target = OfferRootLocator.tapTarget(accept, config.policy.tap.maxTargetShare, screenHeight)
        fun text(n: UiNode): String = BoltScreenReader.clean(n.text ?: n.description.orEmpty())
        val price = ids.price.firstNotNullOfOrNull { id ->
            find(id).firstNotNullOfOrNull { n ->
                val t = text(n)
                if (app == RideApp.BOLT) BoltScreenReader.fareOf(t) else PetraScreenReader.fareOf(t)
            }
        }
        val minutes = ids.time.firstNotNullOfOrNull { id ->
            find(id).firstNotNullOfOrNull { n -> PetraScreenReader.MINUTES.group(text(n), 1)?.replace(',', '.')?.toDoubleOrNull()?.toInt() }
        }
        if (price == null && minutes == null) return null
        if (decide && price == null && config.priceFilterOn) return null
        if (decide && minutes == null && config.timeFilterOn) return null
        val b = target.bounds()
        return ParsedRide(
            provider = app.name.lowercase(), price = price, minutes = minutes, acceptNode = target, addressAmbiguous = true,
            clickX = b.centerX, clickY = b.centerY, fromFastIds = true, priceSource = if (price != null) "id" else "",
        )
    }

    /** The id read against the walk's on the same offer: agree, or what differs (none = the ids found no offer). */
    fun compare(walk: ParsedRide, ids: ParsedRide?): String {
        if (ids == null) return "none"
        if (walk.price != null && ids.price != walk.price) return "price"
        if (ids.minutes != null && walk.minutes != null && ids.minutes != walk.minutes) return "minutes"
        val box = walk.acceptNode?.let { runCatching { it.bounds() }.getOrNull() } ?: return "accept"
        return if (ids.clickX in box.left..box.right && ids.clickY in box.top..box.bottom) "agree" else "accept"
    }
}
