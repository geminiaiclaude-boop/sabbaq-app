package app.sabbaq.core

import kotlin.math.roundToLong

/** java.lang.Math's helpers the engine used, with the same constants and rounding, for both the phone and the interpreter. */
object Num {
    private const val DEG_TO_RAD = 0.017453292519943295
    private const val RAD_TO_DEG = 57.29577951308232
    fun toRadians(deg: Double): Double = deg * DEG_TO_RAD
    fun toDegrees(rad: Double): Double = rad * RAD_TO_DEG
    /** `app.sabbaq.core.Num.round(double)`: nearest, ties toward positive infinity. */
    // NaN is 0 as java.lang.Math.round gives it; roundToLong threw (audit A1-23).
    /**
     * A 64-bit FNV-1a digest of [s] with its length, as 17+ hex chars: a cache key for a long text (zones JSON) where
     * String.hashCode's 32 bits could make two different lists one entry (audit A2-13).
     */
    fun digest(s: String): String {
        var h = -0x340d631b7bdddcdbL
        for (c in s) {
            h = h xor c.code.toLong()
            h *= 0x100000001b3L
        }
        return "${s.length.toString(16)}:${h.toULong().toString(16)}"
    }

    fun round(x: Double): Long = if (x.isNaN()) 0L else x.roundToLong()
}
