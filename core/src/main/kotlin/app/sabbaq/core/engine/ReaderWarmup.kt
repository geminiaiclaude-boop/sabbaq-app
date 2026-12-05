package app.sabbaq.core.engine

import app.sabbaq.core.Bounds

/**
 * The first offer after the service connects pays for code that has never run: patterns compiled, classes
 * loaded, the reader interpreted before the runtime compiles it. Reading made-up offer screens once, off the
 * main thread, pays that before a real offer arrives.
 */
object ReaderWarmup {
    private class Node(
        override val text: String? = null,
        override val viewId: String? = null,
        override val isClickable: Boolean = false,
        private val box: Bounds = Bounds(0, 0, 1080, 2400),
        private val kids: List<Node> = emptyList(),
    ) : UiNode {
        private var up: Node? = null
        init { kids.forEach { it.up = this } }
        override val description: String? = null
        override val className: String? = if (isClickable) "android.widget.Button" else "android.widget.TextView"
        override val isEnabled = true
        override val childCount get() = kids.size
        override fun child(index: Int): UiNode? = kids.getOrNull(index)
        override fun parent(): UiNode? = up
        override fun bounds() = box
        override fun findByViewId(viewId: String): List<UiNode> = emptyList()
        override fun click() = false
    }

    private fun row(top: Int) = Bounds(40, top, 1040, top + 60)

    /** The made-up screens: also the remote engine's self-test (RemoteEngine reads them both ways before going live). */
    val screens: List<Pair<RideApp, UiNode>> get() = SCREENS

    private val SCREENS: List<Pair<RideApp, Node>> = listOf(
        RideApp.JEENY to Node(kids = listOf(Node("يبعُد 4 دقائق", box = row(1200)), Node("25.50 ر.س", box = row(1300)),
            Node("حي النرجس، الرياض", box = row(1400)), Node("قبول العرض", isClickable = true, box = row(2200)))),
        RideApp.JEENY to Node(kids = listOf(Node("12 mins", box = row(1200)), Node("JOD 12.34", box = row(1300)), Node("Accept", isClickable = true, box = row(2200)))),
        RideApp.BOLT to Node(kids = listOf(Node("21.84 ر.س", box = row(1000)), Node("3 دقيقة", box = row(1100)), Node("1.4 km", box = row(1150)),
            Node("طريق الملك فهد، الرياض", box = row(1300)), Node("قبول", isClickable = true, box = row(2200)))),
        RideApp.PETRA to Node(kids = listOf(Node("1.68 د.أ", "x:id/estimated_trip_price", box = row(1200)), Node("4 دقيقة", "x:id/estimated_time_to_pick_up", box = row(1300)),
            Node("قبول", "x:id/accept_button", isClickable = true, box = row(2200)))),
    )

    /**
     * Reads each made-up screen [rounds] times; returns how many offers were read, for the test. Each offer is decided
     * with the driver's conditions and with price and time conditions on (their checks run then, whatever the driver
     * set), its touch aimed, and the screen checked as after an accept (audit 09 P1-1): the first real offer pays for
     * none of them.
     */
    fun run(config: EngineConfig, rounds: Int = 3): Int {
        var offers = 0
        val conditions = config.copy(priceEnabled = true, minPrice = 1.0, maxPrice = 500.0, timeEnabled = true, minTime = 0, maxTime = 30)
        repeat(rounds) {
            for ((app, screen) in SCREENS) {
                val ride = runCatching { RideApps.read(app, screen, 2400, config, null, { 0L }, minutesSettled = true) }.getOrNull()
                if (ride?.acceptNode != null) {
                    offers++
                    runCatching { DecisionEngine.decide(ride, config) }
                    runCatching { DecisionEngine.decide(ride, conditions, app == RideApp.BOLT) }
                    runCatching { TouchAim.aim(540, 2230, ride.acceptNode?.bounds(), false, 0, 0, Bounds(0, 0, 1080, 2400)) }
                    runCatching { PostAcceptVerifier.verify(screen, config.policy, app) }
                }
            }
        }
        return offers
    }
}
