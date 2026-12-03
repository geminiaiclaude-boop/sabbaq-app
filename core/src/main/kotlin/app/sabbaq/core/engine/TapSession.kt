package app.sabbaq.core.engine

/**
 * The tap being sent, as one state (audit 09 P2-1, first part of the accept cycle's explicit state machine): the host
 * kept four loose fields for it (the package's methods, the pending tap none of whose taps went out yet, its screen
 * profile, whether a click the ride app holds may still land), and nothing tied them to one offer, so the methods of
 * one tap reached the next and a profile could outlive its tap. Every field now belongs to the tap it was set for, and
 * a transition for another tap changes nothing.
 */
class TapSession {
    sealed class State {
        object Idle : State()
        /** Being sent: the methods the package chose for it (null = the policy's). */
        data class Sending(val pending: PendingRide, val methods: List<String>?, val profileId: String?) : State()
        /** No tap of it went out yet while its retries may still send one; [held]: a click the ride app holds may land. */
        data class Unsent(val pending: PendingRide, val methods: List<String>?, val profileId: String?, val held: Boolean) : State()
    }

    @app.sabbaq.core.Shared var state: State = State.Idle
        private set

    /** A tap starts: its own methods, nothing of the previous tap. */
    fun start(pending: PendingRide, methods: List<String>?, profileId: String?) { state = State.Sending(pending, methods, profileId) }

    /** The package's methods for [pending]'s ladder, or null (the policy's) for any other tap. */
    fun methodsFor(pending: PendingRide?): List<String>? = when (val s = state) {
        is State.Sending -> s.methods.takeIf { s.pending === pending }
        is State.Unsent -> s.methods.takeIf { s.pending === pending }
        State.Idle -> null
    }

    /** The methods of the tap being sent now, whichever it is (the ladder runs for the current tap only). */
    val currentMethods: List<String>? get() = when (val s = state) {
        is State.Sending -> s.methods
        is State.Unsent -> s.methods
        State.Idle -> null
    }

    /** The card was rebuilt under the tap (RETRY_NOW): none of its taps went out yet. */
    fun notSentYet(pending: PendingRide, held: Boolean) {
        val s = state
        if (s is State.Sending && s.pending === pending) state = State.Unsent(pending, s.methods, s.profileId, held)
        else if (s !is State.Unsent || s.pending !== pending) state = State.Unsent(pending, null, null, held)
    }

    fun isUnsent(pending: PendingRide): Boolean = (state as? State.Unsent)?.pending === pending

    /** [isUnsent] and no held click may land: the confirmation window gives it up instead of judging it. */
    fun unsentNotHeld(pending: PendingRide): Boolean = (state as? State.Unsent)?.let { it.pending === pending && !it.held } == true

    /**
     * A retry sent [pending]'s first tap: from here it is a tap like any other. Returns true with the profile whose
     * follow-up taps start now, false when it was not the unsent tap.
     */
    fun firstSent(pending: PendingRide): Pair<Boolean, String?> {
        val s = state as? State.Unsent ?: return false to null
        if (s.pending !== pending) return false to null
        state = State.Sending(pending, s.methods, s.profileId)
        return true to s.profileId
    }

    /**
     * No tap of [pending] went out and none will. Returns whether the flow gives it up (OfferFlow.onNotDispatched): not
     * when a held click may still land, and with [retriesOnly] (where the retries end) only for the unsent tap.
     */
    fun giveUp(pending: PendingRide, retriesOnly: Boolean): Boolean {
        val s = state as? State.Unsent
        val mine = s?.pending === pending
        if (retriesOnly && !mine) return false
        val held = mine && s!!.held
        if (mine) state = State.Sending(pending, s!!.methods, s.profileId)
        return !held
    }
}
