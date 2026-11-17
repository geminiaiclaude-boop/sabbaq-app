package app.sabbaq.core

import kotlin.math.roundToLong

/** java.lang.Math's helpers the engine used, with the same constants and rounding, for both the phone and the interpreter. */
object Num {
    private const val DEG_TO_RAD = 0.017453292519943295
    private const val RAD_TO_DEG = 57.29577951308232
    fun toRadians(deg: Double): Double = deg * DEG_TO_RAD
    fun toDegrees(rad: Double): Double = rad * RAD_TO_DEG
    /** `app.sabbaq.core.Num.round(double)`: nearest, ties toward positive infinity. */
    fun round(x: Double): Long = x.roundToLong()
}
