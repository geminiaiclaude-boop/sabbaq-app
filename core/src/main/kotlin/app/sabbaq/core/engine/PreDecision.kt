package app.sabbaq.core.engine

/**
 * A decision made before the flow's own (audit 09 P1-1): the zone wait decides the booked read to know whether to wait
 * for the destination's place, and the flow used to decide the same read again. It is used again only for that very
 * read ([ride] the same object), the same conditions and the same app; anything else is decided anew.
 */
class PreDecision(private val ride: ParsedRide, private val config: EngineConfig, private val isBolt: Boolean, private val decision: Decision) {
    fun decisionFor(parsed: ParsedRide, config: EngineConfig, isBolt: Boolean): Decision? =
        decision.takeIf { parsed === ride && isBolt == this.isBolt && (config === this.config || config == this.config) }
}
