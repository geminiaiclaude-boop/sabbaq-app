package app.sabbaq.core.engine

/** The control on a confirmed trip's screen that opens the map, for the driver's «open the map» option. */
object DirectionsButton {
    /** Tries after the accept is confirmed, as the trip screen settles (milliseconds between tries). */
    val DELAYS_MS = longArrayOf(360L, 500L, 850L, 1400L, 2200L)
    private const val MAX_NODES = 500
    /** Jeeny 24.1.0 in English labels the trip's map control «Navigate» (field samples `no_directions`, 2026-11-14..17). */
    val JEENY = listOf("عرض الاتجاهات", "view directions", "navigate")
    val BOLT_IDS = listOf("externalNavigationButton")
    val PETRA = listOf("التنقل", "navigate")
    val GOOGLE = listOf("جوجل", "google")

    /** The longest text taken for a control's label. */
    private const val MAX_LABEL = 40

    fun find(root: UiNode, app: RideApp, policy: EnginePolicy = EnginePolicy.DEFAULT): UiNode? {
        val jeeny = policy.words("maps.jeeny")
        val boltIds = policy.list("maps.bolt_ids")
        val petra = policy.words("maps.petra")
        val google = policy.words("maps.google")
        val queue = ArrayDeque<UiNode>().apply { addLast(root) }
        var visited = 0
        var petraWord: UiNode? = null
        var googleSeen = false
        while (queue.isNotEmpty() && visited++ < MAX_NODES) {
            val node = queue.removeFirst()
            // A control's own label, never a line of text that only mentions the word (Gemini 279 #118: a chat message
            // reading «please navigate…» on a clickable bubble was a match).
            val lower = (node.text ?: node.description).orEmpty().lowercase().takeIf { it.length <= MAX_LABEL }.orEmpty()
            when (app) {
                // A word with no control to press over it (a line of text) is passed, and the search goes on to the
                // button itself (audit 09 P1-6: the first «navigate» text was returned and pressed to no effect).
                RideApp.JEENY -> if (jeeny.any { it in lower }) target(node)?.let { return it }
                RideApp.BOLT -> if (node.viewId?.substringAfterLast('/') in boltIds) target(node)?.let { return it }
                RideApp.PETRA -> {
                    if (google.any { it in lower }) googleSeen = true
                    if (petraWord == null && petra.any { it in lower }) petraWord = target(node)
                }
            }
            for (i in 0 until node.childCount) { if (visited + queue.size >= MAX_NODES) break; runCatching { node.child(i) }.getOrNull()?.let { queue.addLast(it) } }
        }
        return if (googleSeen) petraWord else null
    }

    /**
     * Whether [app]'s window is searched for the map control. With two ride apps open the window in front can be the
     * other one's, whose menu may carry the same word: only the app whose offer was accepted is searched.
     */
    fun searches(app: RideApp?, accepted: RideApp?): Boolean = app != null && (accepted == null || app == accepted)

    /** The enabled control [node] belongs to (itself or up to four parents), or null when none can be pressed. */
    private fun target(node: UiNode): UiNode? {
        var current: UiNode? = node
        var hops = 0
        while (current != null && hops++ < 4) {
            if (current.isClickable && runCatching { current.isEnabled }.getOrDefault(true)) return current
            current = runCatching { current!!.parent() }.getOrNull()
        }
        return null
    }
}

/**
 * Accessibility can be on in the system while the service is not running (the system killed it): the setting
 * looks right and nothing is read. A short gap is normal while the service reconnects.
 */
object A11yHealth {
    const val GRACE_MS = 45_000L

    /** When the running service went missing, 0 when nothing is missing. */
    fun missingSince(enabledInSystem: Boolean, running: Boolean, since: Long, nowMs: Long): Long = when {
        !enabledInSystem || running -> 0L
        since == 0L || since > nowMs -> nowMs
        else -> since
    }

    fun dead(since: Long, nowMs: Long): Boolean = since != 0L && nowMs - since >= GRACE_MS
}

/** Whether the connection is too slow for a driver to rely on: two poor probes in a row, so one slow answer never shows. */
object NetworkQuality {
    const val PROBE_EVERY_MS = 5_000L
    const val TIMEOUT_MS = 1_200
    const val POOR_MS = 800L

    fun poorProbe(latencyMs: Long?): Boolean = latencyMs == null || latencyMs >= POOR_MS

    fun weak(poorInARow: Int): Boolean = poorInARow >= 2
}
